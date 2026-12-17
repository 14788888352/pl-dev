package t.mma.hooks.items.profileid

/** Exact network scene ABI used by the group profile providers. */
internal enum class ProfileGroupAbi(
    val versionName: String,
    val versionCode: Long,
    val memberDetailOwner: String,
    val memberDetailConstructor: String,
    val memberDetailType: Int,
    val memberDetailUri: String,
    val createRoomOwner: String,
    val createRoomConstructor: String,
    val createRoomType: Int,
    val createRoomUri: String,
    val supported: Boolean,
) {
    WX_8078(
        versionName = "8.0.78",
        versionCode = 3180L,
        memberDetailOwner = "qn.w",
        memberDetailConstructor = "(String,int):void",
        memberDetailType = 551,
        memberDetailUri = "/cgi-bin/micromsg-bin/getchatroommemberdetail",
        createRoomOwner = "qn.o",
        createRoomConstructor = "(String,List,String,String):void",
        createRoomType = 119,
        createRoomUri = "/cgi-bin/micromsg-bin/createchatroom",
        supported = true,
    ),
    WX_8080(
        versionName = "8.0.80",
        versionCode = 3220L,
        memberDetailOwner = "tn.x",
        memberDetailConstructor = "(String,int):void",
        memberDetailType = 551,
        memberDetailUri = "/cgi-bin/micromsg-bin/getchatroommemberdetail",
        createRoomOwner = "tn.p",
        createRoomConstructor = "(String,List,String,String):void",
        createRoomType = 119,
        createRoomUri = "/cgi-bin/micromsg-bin/createchatroom",
        supported = false,
    );

    companion object {
        fun from(versionName: String?, versionCode: Long): ProfileGroupAbi? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }

        fun evidence(profile: ProfileGroupAbi): String =
            "${profile.versionName}/${profile.versionCode} detail=${profile.memberDetailOwner}" +
                "${profile.memberDetailConstructor} type=${profile.memberDetailType} uri=${profile.memberDetailUri}; " +
                "create=${profile.createRoomOwner}${profile.createRoomConstructor}" +
                " type=${profile.createRoomType} uri=${profile.createRoomUri}"
    }
}
