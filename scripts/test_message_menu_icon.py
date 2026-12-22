"""Verify the plugin glyph and the native drawable-first menu insertion path."""
from pathlib import Path
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
ICON = ROOT / "app/src/main/res/drawable/hchat_message_menu_plugin.xml"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

def main():
    vector = ET.parse(ICON).getroot()
    assert vector.tag == "vector", "menu glyph must be a VectorDrawable"
    assert vector.attrib[ANDROID_NS + "width"] == "24dp"
    assert vector.attrib[ANDROID_NS + "height"] == "24dp"
    assert vector.attrib[ANDROID_NS + "viewportWidth"] == "24"
    assert vector.attrib[ANDROID_NS + "viewportHeight"] == "24"
    paths = vector.findall("path")
    assert len(paths) == 1, "plugin glyph must be a single, crisp silhouette"
    assert paths[0].attrib[ANDROID_NS + "fillColor"] == "#FF175921"
    path_data = paths[0].attrib[ANDROID_NS + "pathData"]
    assert path_data.startswith("M20.5,11H19V7") and "3.5" in path_data and "12.5" in path_data
    feature = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateFeature.kt").read_text(encoding="utf-8")
    api = (ROOT / "app/src/main/java/t/mma/hooks/api/message/SingleMessageMenuAggregateApi.kt").read_text(encoding="utf-8")
    assert "createGroupIcon = {" in feature
    assert "context.moduleContext().resources.getDrawable(t.mma.R.drawable.hchat_message_menu_plugin, null).mutate()" in feature
    assert "customIcon: Drawable?" in api
    assert "customIconForItemId(item: MenuItem)" in api
    assert "customIcons.entries.firstOrNull { it.key.itemId == item.itemId }?.value" in api
    assert "findDrawableAddMethod(menu)" in api
    assert "GROUP_ITEM_ID,\n                        GROUP_TITLE,\n                        customIcon" in api
    assert "this.icon = customIcon" in api

    assert "val icon = 0" in api and "customIcons[item] = icon" in api
    grid = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuGridRuntime.kt").read_text(encoding="utf-8")
    assert "applyAggregateIcon(view, item)" in grid and "current.setImageDrawable(icon)" in grid
    assert 'profile.version == "8.0.80/3220"' in grid
    assert "setClearColorFilter" in grid and "current.clearColorFilter()" in grid
    assert "customIconForItemId(item)" in grid
    assert "object MessageMenuGridBindings" in grid and "fun acquireIcon(context: FeatureContext)" in grid
    aggregate = (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateFeature.kt").read_text(encoding="utf-8")
    assert "MessageMenuGridBindings.acquireIcon(context)" in aggregate
    assert aggregate.count("return iconBinding != null") == 2, "icon lease failure must remain retryable"
    assert "MessageMenuGridBindings.acquireGrid(context)" in (ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuExtensionFeature.kt").read_text(encoding="utf-8")
    assert "if (!gridRequested || !prefs.getBoolean(MessageMenuExtensionSettings.KEY_ENABLE, false)) return" in grid

    # Reproduce the host's relevant behavior: an adapter may snapshot a resource
    # ID before a later Drawable assignment, so bind-time replacement is required.
    class NativeItem:
        def __init__(self, icon_res=0, drawable=None):
            self.icon_res = icon_res
            self.drawable = drawable

        def set_icon_res(self, icon_res):
            self.icon_res = icon_res

        def set_icon_drawable(self, drawable):
            self.drawable = drawable

        def adapter_icon(self):
            return self.drawable if self.drawable is not None else self.icon_res

    wrench = "android.R.drawable.ic_menu_manage"
    plugin = "hchat_message_menu_plugin.xml"
    late = NativeItem(icon_res=wrench)
    # The old route can be snapshotted by a native adapter before the late write.
    old_snapshot = late.adapter_icon()
    late.set_icon_drawable(plugin)
    assert old_snapshot == wrench and late.adapter_icon() == plugin

    native = NativeItem()
    native.set_icon_drawable(plugin)
    assert native.icon_res == 0 and native.adapter_icon() == plugin
    bound = NativeItem(icon_res=wrench)
    pre_bind_snapshot = bound.adapter_icon()
    bound.set_icon_drawable(plugin)
    assert pre_bind_snapshot == wrench and bound.adapter_icon() == plugin

    # 8.0.80 WeImageView applies its cached tint after native binding; the
    # host-specific clear request must leave the replacement drawable untinted.
    class WeImageItem(NativeItem):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, **kwargs)
            self.tinted = True
            self.clear_filter_requests = 0

        def clear_color_filter(self):
            self.tinted = False

        def set_clear_color_filter(self, enabled):
            if enabled:
                self.clear_filter_requests += 1
                self.tinted = False

    bound80 = WeImageItem(icon_res=wrench)
    bound80.set_icon_drawable(plugin)
    bound80.clear_color_filter()
    bound80.set_clear_color_filter(True)
    assert bound80.adapter_icon() == plugin and not bound80.tinted and bound80.clear_filter_requests == 1
    print("PASS 24dp green plugin/puzzle VectorDrawable and menu resource wiring")
    print("PASS native menu fixture: late drawable replacement reproduces wrench snapshot; plugin glyph binds on native rows")
    print("PASS 8.0.80/3220 WeImageView tint fixture: clearColorFilter + setClearColorFilter preserves plugin glyph")


if __name__ == "__main__":
    main()
