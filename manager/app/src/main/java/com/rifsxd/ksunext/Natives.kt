package com.rifsxd.ksunext

/**
 * Exact JNI binding matching app/src/main/cpp/jni.cc (KernelSU-Next UAPI v4).
 * Package name com.rifsxd.ksunext is retained solely to preserve JNI symbol names.
 */
object Natives {
    const val MINIMAL_SUPPORTED_KERNEL = 33188
    const val KERNEL_SU_DOMAIN = "u:r:ksu:s0"
    const val ROOT_UID = 0
    const val ROOT_GID = 0
    const val FLAG_KSU_NO_NEW_PRIVS = 1L

    private const val NON_ROOT_DEFAULT_PROFILE_KEY = "$"
    private const val NOBODY_UID = 9999

    @Volatile
    var loaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("kernelsu")
            loaded = true
        } catch (_: Throwable) {
            loaded = false
        }
    }

    val version: Int
        external get

    val kernelUAPIVersion: Int
        external get

    val managerUAPIVersion: Int
        external get

    val isSafeMode: Boolean
        external get

    val isLkmMode: Boolean
        external get

    val isLkmBundled: Boolean
        external get

    val isLateLoadMode: Boolean
        external get

    val isManager: Boolean
        external get

    external fun uidShouldUmount(uid: Int): Boolean
    external fun getManagerAppid(): Int
    external fun getHookMode(): String?
    external fun getVersionTag(): String?
    external fun isZygiskEnabled(): Boolean
    external fun getAppProfile(key: String?, uid: Int): Profile
    external fun setAppProfile(profile: Profile?): Boolean
    external fun isSuEnabled(): Boolean
    external fun setSuEnabled(enabled: Boolean): Boolean
    external fun isKernelUmountEnabled(): Boolean
    external fun setKernelUmountEnabled(enabled: Boolean): Boolean
    external fun isAdbRootEnabled(): Boolean
    external fun setAdbRootEnabled(enabled: Boolean): Boolean
    external fun isSelinuxHideEnabled(): Boolean
    external fun setSelinuxHideEnabled(enabled: Boolean): Int
    external fun isAvcSpoofEnabled(): Boolean
    external fun setAvcSpoofEnabled(enabled: Boolean): Boolean
    external fun getSuperuserCount(): Int
    external fun getUserName(uid: Int): String?

    fun setDefaultUmountModules(umountModules: Boolean): Boolean =
        setAppProfile(
            Profile(
                name = NON_ROOT_DEFAULT_PROFILE_KEY,
                currentUid = NOBODY_UID,
                allowSu = false,
                nonRootUseDefault = false,
                umountModules = umountModules,
            )
        )

    fun isDefaultUmountModules(): Boolean =
        runCatching { getAppProfile(NON_ROOT_DEFAULT_PROFILE_KEY, NOBODY_UID).umountModules }.getOrDefault(false)

    data class Profile(
        var name: String = "",
        var currentUid: Int = 0,
        var allowSu: Boolean = false,
        var rootUseDefault: Boolean = true,
        var rootTemplate: String? = null,
        var uid: Int = ROOT_UID,
        var gid: Int = ROOT_GID,
        var groups: MutableList<Int> = mutableListOf(),
        var capabilities: MutableList<Int> = mutableListOf(),
        var context: String = KERNEL_SU_DOMAIN,
        var namespace: Int = Namespace.INHERITED.ordinal,
        var nonRootUseDefault: Boolean = true,
        var umountModules: Boolean = true,
        var rules: String = "",
        var flags: Long = FLAG_KSU_NO_NEW_PRIVS,
    ) {
        enum class Namespace {
            INHERITED,
            GLOBAL,
            INDIVIDUAL,
        }

        constructor() : this("")
    }
}
