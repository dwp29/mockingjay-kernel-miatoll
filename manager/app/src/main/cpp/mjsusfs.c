#include <errno.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#define KSU_INSTALL_MAGIC1 0xDEADBEEF
#define SUSFS_MAGIC 0xFAFAFAFA

#define CMD_SUSFS_ADD_SUS_PATH 0x55550
#define CMD_SUSFS_HIDE_SUS_MNTS_FOR_NON_SU_PROCS 0x55561
#define CMD_SUSFS_SET_UNAME 0x55590
#define CMD_SUSFS_ENABLE_LOG 0x555a0
#define CMD_SUSFS_SET_CMDLINE_OR_BOOTCONFIG 0x555b0
#define CMD_SUSFS_ADD_OPEN_REDIRECT 0x555c0
#define CMD_SUSFS_SHOW_VERSION 0x555e1
#define CMD_SUSFS_SHOW_ENABLED_FEATURES 0x555e2
#define CMD_SUSFS_SHOW_VARIANT 0x555e3
#define CMD_SUSFS_ENABLE_AVC_LOG_SPOOFING 0x60010
#define CMD_SUSFS_SET_PRIORITY_UID_FILTER 0x60030

#define SUSFS_MAX_LEN_PATHNAME 256
#define SUSFS_FAKE_CMDLINE_OR_BOOTCONFIG_SIZE 8192
#define SUSFS_ENABLED_FEATURES_SIZE 8192
#define __NEW_UTS_LEN 64

/* NoMount v20 protocol (matches fs/nomount/nomount.h) */
#define NOMOUNT_MAGIC_SIG 0x4E4F4D4F554E54ULL
#define NM_FLAG_IS_DIR      (1U << 0)
#define NM_FLAG_VIRTUAL_DIR (1U << 1)
#define NM_FLAG_WHITEOUT    (1U << 2)
#define NM_STATUS_UNSET     (-9999)

enum {
    NM_CMD_UNSPEC = 0,
    NM_CMD_GET_VERSION,
    NM_CMD_ADD_RULE,
    NM_CMD_DEL_RULE,
    NM_CMD_ADD_UID,
    NM_CMD_DEL_UID,
    NM_CMD_CLEAR_ALL,
    NM_CMD_CLEAR_RULES,
    NM_CMD_CLEAR_UIDS,
    NM_CMD_GET_LIST,
    NM_CMD_GET_UIDS,
};

struct nm_payload {
    uint64_t magic;
    uint32_t cmd;
    uint32_t target_uid;
    int32_t  status;
    uint32_t arg1;
    uint32_t data_size;
    char     buffer[4068];
} __attribute__((packed));

_Static_assert(sizeof(struct nm_payload) == 4096, "nm_payload must be 4096 bytes");

struct nm_rule_hdr {
    uint32_t flags;
    uint32_t uid;
    uint16_t v_len;
    uint16_t r_len;
} __attribute__((packed));

struct nm_del_hdr {
    uint32_t uid;
    uint16_t v_len;
} __attribute__((packed));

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

struct st_susfs_open_redirect {
    char target_pathname[SUSFS_MAX_LEN_PATHNAME];
    char redirected_pathname[SUSFS_MAX_LEN_PATHNAME];
    int uid_scheme;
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

static struct nm_payload *nm_alloc_payload(void) {
    void *ptr = mmap(NULL, sizeof(struct nm_payload), PROT_READ | PROT_WRITE,
                     MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (ptr == MAP_FAILED) return NULL;
    memset(ptr, 0, sizeof(struct nm_payload));
    return (struct nm_payload *)ptr;
}

static void nm_free_payload(struct nm_payload *p) {
    if (p) munmap(p, sizeof(struct nm_payload));
}

static int nm_invoke(struct nm_payload *p, uint32_t cmd) {
    static const long keyrings[3] = { -1, -4, -2 };
    p->magic = NOMOUNT_MAGIC_SIG;
    p->cmd = cmd;
    p->status = NM_STATUS_UNSET;
    uintptr_t uaddr = (uintptr_t)p;
    for (int i = 0; i < 3; ++i) {
        syscall(__NR_add_key, "nomount", "mj", &uaddr, sizeof(uaddr), keyrings[i]);
        if (p->status != NM_STATUS_UNSET) {
            return p->status;
        }
    }
    return -ENODEV;
}

static void json_print_escaped(const char *s) {
    putchar('"');
    for (; *s; ++s) {
        unsigned char c = (unsigned char)*s;
        if (c == '"' || c == '\\') {
            putchar('\\');
            putchar(c);
        } else if (c >= 0x20 && c < 0x7f) {
            putchar(c);
        }
    }
    putchar('"');
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr,
                "usage: libmjsusfs.so <version|variant|features|set_uname|hide_mounts|avc_spoof|priority_filter|add_sus_path|open_redirect|enable_log|nm_version|nm_status|nm_inject|nm_whiteout|nm_del|nm_block_uid|nm_unblock_uid|nm_list|nm_clear> [args...]\n");
        return 2;
    }

    const char *op = argv[1];

    /* --- SUSFS v2.4.0 commands --- */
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

    if (strcmp(op, "open_redirect") == 0 && argc >= 4) {
        struct st_susfs_open_redirect info;
        memset(&info, 0, sizeof(info));
        strncpy(info.target_pathname, argv[2], SUSFS_MAX_LEN_PATHNAME - 1);
        strncpy(info.redirected_pathname, argv[3], SUSFS_MAX_LEN_PATHNAME - 1);
        info.uid_scheme = (argc >= 5) ? atoi(argv[4]) : 0;
        info.err = -1;
        susfs_call(CMD_SUSFS_ADD_OPEN_REDIRECT, &info);
        if (info.err == 0) {
            printf("OK:%s->%s\n", info.target_pathname, info.redirected_pathname);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", info.err);
        return 1;
    }

    /* --- NoMount v20 VFS subsystem commands --- */
    if (strcmp(op, "nm_version") == 0) {
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        int rc = nm_invoke(p, NM_CMD_GET_VERSION);
        if (rc == 0 && p->data_size > 0) {
            size_t n = p->data_size < sizeof(p->buffer) - 1 ? p->data_size : sizeof(p->buffer) - 1;
            p->buffer[n] = '\0';
            printf("%s\n", p->buffer);
            nm_free_payload(p);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        nm_free_payload(p);
        return 1;
    }

    if (strcmp(op, "nm_status") == 0) {
        struct nm_payload *p = nm_alloc_payload();
        if (!p) {
            printf("{\"active\":false,\"version\":\"\",\"rules\":0,\"uids\":0}\n");
            return 0;
        }
        int rc = nm_invoke(p, NM_CMD_GET_VERSION);
        if (rc != 0) {
            printf("{\"active\":false,\"version\":\"\",\"rules\":0,\"uids\":0}\n");
            nm_free_payload(p);
            return 0;
        }
        char ver[64] = {0};
        size_t vn = p->data_size < sizeof(ver) - 1 ? p->data_size : sizeof(ver) - 1;
        memcpy(ver, p->buffer, vn);

        int rules = 0;
        uint32_t next_idx = 0;
        for (int iter = 0; iter < 64; ++iter) {
            memset(p, 0, sizeof(*p));
            p->arg1 = next_idx;
            if (nm_invoke(p, NM_CMD_GET_LIST) != 0 || p->data_size == 0) break;
            uint32_t off = 0;
            uint32_t lim = p->data_size <= sizeof(p->buffer) ? p->data_size : sizeof(p->buffer);
            while (off + sizeof(struct nm_rule_hdr) <= lim) {
                struct nm_rule_hdr h;
                memcpy(&h, p->buffer + off, sizeof(h));
                off += sizeof(h);
                if (off + h.v_len + h.r_len > lim) break;
                off += h.v_len + h.r_len;
                rules++;
            }
            if (p->arg1 <= next_idx) break;
            next_idx = p->arg1;
        }

        int uids = 0;
        uint32_t uid_cursor = 0;
        for (int iter = 0; iter < 16; ++iter) {
            memset(p, 0, sizeof(*p));
            p->arg1 = uid_cursor;
            if (nm_invoke(p, NM_CMD_GET_UIDS) != 0 || p->data_size < 4) break;
            int cnt = (int)(p->data_size / 4);
            uids += cnt;
            if (cnt < (int)(sizeof(p->buffer) / 4)) break;
            uid_cursor = p->arg1;
        }

        printf("{\"active\":true,\"version\":");
        json_print_escaped(ver);
        printf(",\"rules\":%d,\"uids\":%d}\n", rules, uids);
        nm_free_payload(p);
        return 0;
    }

    if (strcmp(op, "nm_inject") == 0 && argc >= 4) {
        const char *vpath = argv[2];
        const char *rpath = argv[3];
        uint32_t uid = (argc >= 5) ? (uint32_t)strtoul(argv[4], NULL, 10) : 0;
        size_t vlen = strlen(vpath);
        size_t rlen = strlen(rpath);
        if (vlen == 0 || rlen == 0 || sizeof(struct nm_rule_hdr) + vlen + rlen > sizeof(((struct nm_payload *)0)->buffer)) {
            fprintf(stderr, "ERR:path_len\n");
            return 1;
        }
        struct stat st;
        uint32_t flags = 0;
        if (stat(rpath, &st) == 0 && S_ISDIR(st.st_mode)) {
            flags |= NM_FLAG_IS_DIR;
        }
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        struct nm_rule_hdr h = { .flags = flags, .uid = uid, .v_len = (uint16_t)vlen, .r_len = (uint16_t)rlen };
        memcpy(p->buffer, &h, sizeof(h));
        memcpy(p->buffer + sizeof(h), vpath, vlen);
        memcpy(p->buffer + sizeof(h) + vlen, rpath, rlen);
        p->data_size = (uint32_t)(sizeof(h) + vlen + rlen);
        int rc = nm_invoke(p, NM_CMD_ADD_RULE);
        nm_free_payload(p);
        if (rc == 0) {
            printf("OK:%s->%s\n", vpath, rpath);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    if (strcmp(op, "nm_whiteout") == 0 && argc >= 3) {
        const char *vpath = argv[2];
        uint32_t uid = (argc >= 4) ? (uint32_t)strtoul(argv[3], NULL, 10) : 0;
        size_t vlen = strlen(vpath);
        if (vlen == 0 || sizeof(struct nm_rule_hdr) + vlen > sizeof(((struct nm_payload *)0)->buffer)) {
            fprintf(stderr, "ERR:path_len\n");
            return 1;
        }
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        struct nm_rule_hdr h = { .flags = NM_FLAG_WHITEOUT, .uid = uid, .v_len = (uint16_t)vlen, .r_len = 0 };
        memcpy(p->buffer, &h, sizeof(h));
        memcpy(p->buffer + sizeof(h), vpath, vlen);
        p->data_size = (uint32_t)(sizeof(h) + vlen);
        int rc = nm_invoke(p, NM_CMD_ADD_RULE);
        nm_free_payload(p);
        if (rc == 0) {
            printf("OK:%s\n", vpath);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    if (strcmp(op, "nm_del") == 0 && argc >= 3) {
        const char *vpath = argv[2];
        uint32_t uid = (argc >= 4) ? (uint32_t)strtoul(argv[3], NULL, 10) : 0;
        size_t vlen = strlen(vpath);
        if (vlen == 0 || sizeof(struct nm_del_hdr) + vlen > sizeof(((struct nm_payload *)0)->buffer)) {
            fprintf(stderr, "ERR:path_len\n");
            return 1;
        }
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        struct nm_del_hdr h = { .uid = uid, .v_len = (uint16_t)vlen };
        memcpy(p->buffer, &h, sizeof(h));
        memcpy(p->buffer + sizeof(h), vpath, vlen);
        p->data_size = (uint32_t)(sizeof(h) + vlen);
        int rc = nm_invoke(p, NM_CMD_DEL_RULE);
        nm_free_payload(p);
        if (rc == 0 || rc == -ENOENT) {
            printf("OK:%s\n", vpath);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    if (strcmp(op, "nm_block_uid") == 0 && argc >= 3) {
        uint32_t uid = (uint32_t)strtoul(argv[2], NULL, 10);
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        p->target_uid = uid;
        int rc = nm_invoke(p, NM_CMD_ADD_UID);
        nm_free_payload(p);
        if (rc == 0 || rc == -EEXIST) {
            printf("OK:%u\n", uid);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    if (strcmp(op, "nm_unblock_uid") == 0 && argc >= 3) {
        uint32_t uid = (uint32_t)strtoul(argv[2], NULL, 10);
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        p->target_uid = uid;
        int rc = nm_invoke(p, NM_CMD_DEL_UID);
        nm_free_payload(p);
        if (rc == 0 || rc == -ENOENT) {
            printf("OK:%u\n", uid);
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    if (strcmp(op, "nm_list") == 0) {
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        uint32_t next_idx = 0;
        int count = 0;
        for (int iter = 0; iter < 64; ++iter) {
            memset(p, 0, sizeof(*p));
            p->arg1 = next_idx;
            int rc = nm_invoke(p, NM_CMD_GET_LIST);
            if (rc != 0) {
                if (iter == 0) {
                    fprintf(stderr, "ERR:%d\n", rc);
                    nm_free_payload(p);
                    return 1;
                }
                break;
            }
            if (p->data_size == 0) break;
            uint32_t off = 0;
            uint32_t lim = p->data_size <= sizeof(p->buffer) ? p->data_size : sizeof(p->buffer);
            while (off + sizeof(struct nm_rule_hdr) <= lim) {
                struct nm_rule_hdr h;
                memcpy(&h, p->buffer + off, sizeof(h));
                off += sizeof(h);
                if (off + h.v_len + h.r_len > lim) break;
                char vbuf[512], rbuf[512];
                size_t vn = h.v_len < sizeof(vbuf) - 1 ? h.v_len : sizeof(vbuf) - 1;
                size_t rn = h.r_len < sizeof(rbuf) - 1 ? h.r_len : sizeof(rbuf) - 1;
                memcpy(vbuf, p->buffer + off, vn); vbuf[vn] = '\0';
                memcpy(rbuf, p->buffer + off + h.v_len, rn); rbuf[rn] = '\0';
                off += h.v_len + h.r_len;
                if (h.flags & NM_FLAG_WHITEOUT) {
                    printf("[WHITEOUT uid=%u] %s\n", h.uid, vbuf);
                } else {
                    printf("[%s uid=%u] %s -> %s\n",
                           (h.flags & NM_FLAG_IS_DIR) ? "DIR" : "FILE",
                           h.uid, vbuf, rbuf);
                }
                count++;
            }
            if (p->arg1 <= next_idx) break;
            next_idx = p->arg1;
        }
        if (count == 0) printf("Belum ada aturan NoMount aktif.\n");
        nm_free_payload(p);
        return 0;
    }

    if (strcmp(op, "nm_clear") == 0) {
        struct nm_payload *p = nm_alloc_payload();
        if (!p) return 1;
        int rc = nm_invoke(p, NM_CMD_CLEAR_ALL);
        nm_free_payload(p);
        if (rc == 0) {
            printf("OK:CLEARED\n");
            return 0;
        }
        fprintf(stderr, "ERR:%d\n", rc);
        return 1;
    }

    fprintf(stderr, "unknown or invalid command: %s\n", op);
    return 2;
}
