#!/usr/bin/env python3
"""Append one branch author and a bounded, center-cropped WebP. Data only; no build/git."""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import warnings

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_ASSETS = ROOT / "app/src/main/assets/branch_authors"
ID_PATTERN = re.compile(r"[a-z0-9][a-z0-9-]{0,63}", re.ASCII)
AVATAR_PATTERN = re.compile(r"[a-z0-9][a-z0-9-]{0,63}\.webp", re.ASCII)
MAX_INPUT_BYTES = 20 * 1024 * 1024
MAX_PIXELS = 24_000_000
MAX_SIDE = 512
MAX_WEBP_BYTES = 128 * 1024
# Keep the maintenance channel aligned with BranchAuthorCatalog's runtime bound.
MAX_MEMBERS = 499


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"JSON 出现重复字段：{key}")
        result[key] = value
    return result


def validate_nickname(nickname: str) -> str:
    if not nickname.strip() or len(nickname) > 80:
        raise ValueError("昵称应为 1～80 个字符且包含可见内容")
    if any(ord(char) < 32 or 127 <= ord(char) <= 159 for char in nickname):
        raise ValueError("昵称含控制字符")
    # Keep intentional spaces and Unicode exactly as entered.
    return nickname


def choose_id(nickname: str, requested: str | None) -> str:
    if requested is not None:
        result = requested
    else:
        result = re.sub(r"[^a-z0-9]+", "-", nickname.lower()).strip("-")[:64].rstrip("-")
        if not result:
            result = "author-" + hashlib.sha256(nickname.encode("utf-8")).hexdigest()[:12]
    if not ID_PATTERN.fullmatch(result):
        raise ValueError("ID 应为小写英文字母、数字和连字符，首字符为字母或数字，最长 64 字符")
    # Windows reserved basenames have special filesystem semantics even with an extension.
    if result in {"con", "prn", "aux", "nul", *(f"com{i}" for i in range(1, 10)),
                  *(f"lpt{i}" for i in range(1, 10))}:
        raise ValueError("ID 命中系统保留文件名")
    return result


def invalid_json_constant(value: str):
    raise ValueError(f"JSON 含非标准数值：{value}")


def read_members(path: Path) -> tuple[bytes, dict]:
    if path.is_symlink() or not path.is_file():
        raise ValueError("成员清单应为已有的普通 members.json 文件")
    original = path.read_bytes()
    if len(original) > 2 * 1024 * 1024:
        raise ValueError("成员清单超出 2 MiB 上限")
    data = json.loads(original.decode("utf-8"), object_pairs_hook=unique_object,
                      parse_constant=invalid_json_constant)
    if not isinstance(data, dict) or type(data.get("schemaVersion")) is not int or data["schemaVersion"] != 1:
        raise ValueError("成员清单应使用 schemaVersion: 1")
    members = data.get("members")
    if not isinstance(members, list):
        raise ValueError("成员清单 members 应为数组")
    if len(members) > MAX_MEMBERS:
        raise ValueError(f"成员清单人数超出 {MAX_MEMBERS} 位上限")
    ids, avatars = set(), set()
    for member in members:
        if not isinstance(member, dict):
            raise ValueError("成员条目应为对象")
        member_id, nickname, avatar = (member.get(key) for key in ("id", "nickname", "avatar"))
        if not isinstance(member_id, str) or not ID_PATTERN.fullmatch(member_id):
            raise ValueError("已有成员 ID 格式异常")
        if not isinstance(nickname, str):
            raise ValueError("已有成员昵称格式异常")
        validate_nickname(nickname)
        if not isinstance(avatar, str) or not AVATAR_PATTERN.fullmatch(avatar):
            raise ValueError("已有头像应为 branch_authors 目录内的安全 WebP 文件名")
        if member_id in ids or avatar in avatars:
            raise ValueError("已有成员 ID 或头像重复")
        ids.add(member_id)
        avatars.add(avatar)
    return original, data


def encode_avatar(source: Path) -> bytes:
    try:
        from PIL import Image, ImageOps, UnidentifiedImageError
    except ImportError as exc:
        raise ValueError("请先安装 Pillow：python -m pip install Pillow") from exc
    if not source.is_file():
        raise ValueError("头像路径应指向已有图片文件")
    with source.open("rb") as stream:
        raw = stream.read(MAX_INPUT_BYTES + 1)
    if not raw or len(raw) > MAX_INPUT_BYTES:
        raise ValueError("头像文件应在 1 字节～20 MiB 内")
    Image.MAX_IMAGE_PIXELS = MAX_PIXELS
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(raw)) as probe:
                if probe.width <= 0 or probe.height <= 0 or probe.width * probe.height > MAX_PIXELS:
                    raise ValueError("头像像素应在 1～2400 万内")
                probe.verify()
            with Image.open(io.BytesIO(raw)) as image:
                # Animated input intentionally uses frame zero. EXIF orientation precedes crop.
                image.seek(0)
                image = ImageOps.exif_transpose(image)
                image.load()
                mode = "RGBA" if "A" in image.getbands() or "transparency" in image.info else "RGB"
                image = image.convert(mode)
                side = min(MAX_SIDE, image.width, image.height)
                image = ImageOps.fit(image, (side, side), method=Image.Resampling.LANCZOS,
                                     centering=(0.5, 0.5))
                # Omit source metadata, and bound encoded bytes even for incompressible input.
                while True:
                    for quality in (88, 80, 72, 64):
                        output = io.BytesIO()
                        image.save(output, format="WEBP", quality=quality, method=6,
                                   exif=b"", icc_profile=b"", xmp=b"")
                        encoded = output.getvalue()
                        if len(encoded) <= MAX_WEBP_BYTES:
                            return encoded
                    if image.width <= 64:
                        raise ValueError("头像编码超出 128 KiB 上限")
                    side = max(64, image.width * 3 // 4)
                    image = image.resize((side, side), Image.Resampling.LANCZOS)
    except (UnidentifiedImageError, OSError, SyntaxError, Image.DecompressionBombError,
            Image.DecompressionBombWarning) as exc:
        raise ValueError(f"头像解码或编码失败：{exc}") from exc


def write_staged(directory: Path, suffix: str, payload: bytes) -> Path:
    fd, name = tempfile.mkstemp(prefix=".branch-author-", suffix=suffix, dir=directory)
    target = Path(name)
    try:
        with os.fdopen(fd, "wb") as output:
            output.write(payload)
            output.flush()
            os.fsync(output.fileno())
    except BaseException:
        target.unlink(missing_ok=True)
        raise
    return target


def append_author(assets_dir: Path, source: Path, nickname: str, member_id: str) -> dict:
    # Validate/encode before touching the asset tree. The supplied assets directory itself is
    # trusted configuration, while IDs/manifest names are always basenames with no traversal.
    encoded = encode_avatar(source)
    if assets_dir.is_symlink() or not assets_dir.is_dir():
        raise ValueError("资源目录应为已有普通目录，并含 schemaVersion 1 的 members.json")
    directory = assets_dir.resolve(strict=True)
    manifest = directory / "members.json"
    lock = directory / ".members.lock"
    fd = None
    avatar_stage = json_stage = None
    published_avatar = False
    committed = False
    avatar = directory / f"{member_id}.webp"
    try:
        try:
            fd = os.open(lock, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError as exc:
            raise ValueError("成员追加正在执行；请等待该进程完成后再运行") from exc
        original, data = read_members(manifest)
        if len(data["members"]) >= MAX_MEMBERS:
            raise ValueError(f"成员人数已达 {MAX_MEMBERS} 位上限")
        if any(member["id"] == member_id for member in data["members"]):
            raise ValueError(f"成员 ID 已存在：{member_id}")
        if any(member["avatar"] == avatar.name for member in data["members"]):
            raise ValueError(f"头像文件名已被已有成员引用：{avatar.name}")
        if avatar.exists() or avatar.is_symlink():
            raise ValueError(f"头像目标文件已存在：{avatar.name}")
        member = {"id": member_id, "nickname": nickname, "avatar": avatar.name}
        data["members"].append(member)
        payload = (json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        avatar_stage = write_staged(directory, ".webp", encoded)
        json_stage = write_staged(directory, ".json", payload)
        if manifest.is_symlink() or manifest.read_bytes() != original:
            raise ValueError("成员清单在追加期间发生变化，请读取最新数据后重试")
        # Publish complete avatar without overwriting an existing file; the JSON rename is the
        # commit point. A crash before that can only leave an unreferenced complete avatar.
        os.link(avatar_stage, avatar)
        published_avatar = True
        os.replace(json_stage, manifest)
        committed = True
        return member
    finally:
        if published_avatar and not committed:
            avatar.unlink(missing_ok=True)
        if avatar_stage is not None:
            avatar_stage.unlink(missing_ok=True)
        if json_stage is not None:
            json_stage.unlink(missing_ok=True)
        if fd is not None:
            os.close(fd)
            lock.unlink(missing_ok=True)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--avatar", type=Path, required=True, help="本地原始头像路径")
    parser.add_argument("--nickname", required=True, help="原样保存的成员昵称")
    parser.add_argument("--id", help="可选稳定 ID，缺省从昵称派生")
    parser.add_argument("--assets-dir", type=Path, default=DEFAULT_ASSETS,
                        help="资源目录；默认仓库 app/src/main/assets/branch_authors")
    args = parser.parse_args(argv)
    try:
        nickname = validate_nickname(args.nickname)
        member_id = choose_id(nickname, args.id)
        member = append_author(args.assets_dir, args.avatar, nickname, member_id)
    except (ValueError, OSError, UnicodeError) as exc:
        print(f"添加失败：{exc}", file=sys.stderr)
        return 1
    print(json.dumps({"added": member, "assetsDir": str(args.assets_dir.resolve()),
                      "build": False, "commit": False}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
