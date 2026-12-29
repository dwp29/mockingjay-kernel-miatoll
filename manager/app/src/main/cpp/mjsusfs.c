#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#define KSU_INSTALL_MAGIC1 0xDEADBEEF
#define SUSFS_MAGIC 0xFAFAFAFA

#define CMD_SUSFS_ADD_SUS_PATH 0x55550
#define CMD_SUSFS_HIDE_SUS_MNTS_FOR_NON_SU_PROCS 0x55561
#define CMD_SUSFS_SET_UNAME 0x55590
#define CMD_SUSFS_ENABLE_LOG 0x555a0
#define CMD_SUSFS_SET_CMDLINE_OR_BOOTCONFIG 0x555b0
#define CMD_SUSFS_SHOW_VERSION 0x555e1
#define CMD_SUSFS_SHOW_ENABLED_FEATURES 0x555e2
#define CMD_SUSFS_SHOW_VARIANT 0x555e3
#define CMD_SUSFS_ENABLE_AVC_LOG_SPOOFING 0x60010
#define CMD_SUSFS_SET_PRIORITY_UID_FILTER 0x60030

#define SUSFS_MAX_LEN_PATHNAME 256
#define SUSFS_FAKE_CMDLINE_OR_BOOTCONFIG_SIZE 8192
#define SUSFS_ENABLED_FEATURES_SIZE 8192
#define __NEW_UTS_LEN 64

struct st_susfs_sus_path {
    char target_pathname[SUSFS_MAX_LEN_PATHNAME];
    int err;
};

struct st_susfs_hide_sus_mnts_for_non_su_procs {
    bool enabled;
    int err;
};

struct st_susfs_uname {
    char release[__NEW_UTS_LEN + 1];
    char version[__NEW_UTS_LEN + 1];
    int err;
};

struct st_susfs_log {
    bool enabled;
    int err;
};

struct st_susfs_avc_log_spoofing {
    bool enabled;
    int err;
};

struct st_susfs_priority_uid_filter {
    bool enabled;
    int err;
};

struct st_susfs_enabled_features {
    char enabled_features[SUSFS_ENABLED_FEATURES_SIZE];
    int err;
};

struct st_susfs_variant {
    char susfs_variant[16];
    int err;
};

struct st_susfs_version {
    char susfs_version[16];
    int err;
};

static long susfs_call(unsigned int cmd, void *arg) {
    return syscall(__NR_reboot, (int)KSU_INSTALL_MAGIC1, (int)SUSFS_MAGIC, cmd, arg);
}

static int parse_bool(const char *s) {
    return (strcmp(s, "1") == 0 || strcmp(s, "true") == 0 || strcmp(s, "on") == 0) ? 1 : 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: libmjsusfs.so <version|variant|features|set_uname|hide_mounts|avc_spoof|priority_filter|add_sus_path|enable_log> [args...]\n");
        return 2;
    }

    const char *op = argv[1];

    if (strcmp(op, "version") == 0) {
        struct st_susfs_version info;
        memset(&info, 0, sizeof(info));
        info.err = -1;
        susfs_call(CMD_SUSFS_SHOW_VERSION, &info);
        if (info.err == 0 && info.susfs_version[0] != '\0') {
            printf("%s\n", info.susfs_version);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "variant") == 0) {
        struct st_susfs_variant info;
        memset(&info, 0, sizeof(info));
        info.err = -1;
        susfs_call(CMD_SUSFS_SHOW_VARIANT, &info);
        if (info.err == 0 && info.susfs_variant[0] != '\0') {
            printf("%s\n", info.susfs_variant);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "features") == 0) {
        struct st_susfs_enabled_features *info = calloc(1, sizeof(*info));
        if (!info) return 1;
        info->err = -1;
        susfs_call(CMD_SUSFS_SHOW_ENABLED_FEATURES, info);
        int rc = (info->err == 0) ? 0 : 1;
        if (rc == 0) {
            printf("%s", info->enabled_features);
        } else {
            fprintf(stderr, "ERR:%d\n", info->err);
        }
        free(info);
        return rc;
    }

    if (strcmp(op, "set_uname") == 0 && argc >= 4) {
        struct st_susfs_uname info;
        memset(&info, 0, sizeof(info));
        strncpy(info.release, argv[2], __NEW_UTS_LEN);
        strncpy(info.version, argv[3], __NEW_UTS_LEN);
        info.err = -1;
        susfs_call(CMD_SUSFS_SET_UNAME, &info);
        if (info.err == 0) {
            printf("OK:%s\n", info.release);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "hide_mounts") == 0 && argc >= 3) {
        struct st_susfs_hide_sus_mnts_for_non_su_procs info;
        memset(&info, 0, sizeof(info));
        info.enabled = parse_bool(argv[2]) != 0;
        info.err = -1;
        susfs_call(CMD_SUSFS_HIDE_SUS_MNTS_FOR_NON_SU_PROCS, &info);
        if (info.err == 0) {
            printf("OK:%d\n", info.enabled ? 1 : 0);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "avc_spoof") == 0 && argc >= 3) {
        struct st_susfs_avc_log_spoofing info;
        memset(&info, 0, sizeof(info));
        info.enabled = parse_bool(argv[2]) != 0;
        info.err = -1;
        susfs_call(CMD_SUSFS_ENABLE_AVC_LOG_SPOOFING, &info);
        if (info.err == 0) {
            printf("OK:%d\n", info.enabled ? 1 : 0);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "priority_filter") == 0 && argc >= 3) {
        struct st_susfs_priority_uid_filter info;
        memset(&info, 0, sizeof(info));
        info.enabled = parse_bool(argv[2]) != 0;
        info.err = -1;
        susfs_call(CMD_SUSFS_SET_PRIORITY_UID_FILTER, &info);
        if (info.err == 0) {
            printf("OK:%d\n", info.enabled ? 1 : 0);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "enable_log") == 0 && argc >= 3) {
        struct st_susfs_log info;
        memset(&info, 0, sizeof(info));
        info.enabled = parse_bool(argv[2]) != 0;
        info.err = -1;
        susfs_call(CMD_SUSFS_ENABLE_LOG, &info);
        if (info.err == 0) {
            printf("OK:%d\n", info.enabled ? 1 : 0);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    if (strcmp(op, "add_sus_path") == 0 && argc >= 3) {
        struct st_susfs_sus_path info;
        memset(&info, 0, sizeof(info));
        strncpy(info.target_pathname, argv[2], SUSFS_MAX_LEN_PATHNAME - 1);
        info.err = -1;
        susfs_call(CMD_SUSFS_ADD_SUS_PATH, &info);
        if (info.err == 0) {
            printf("OK:%s\n", info.target_pathname);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    fprintf(stderr, "unknown or invalid command: %s\n", op);
    return 2;
}
