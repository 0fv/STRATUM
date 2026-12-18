// The CLI runs as a child of the camera app. Do not inherit its network capabilities.
#include <stddef.h>
#include <errno.h>
#include <signal.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#define REJECT_CALL(x) BPF_JUMP(BPF_JMP|BPF_JEQ|BPF_K, __NR_##x, 0, 1), BPF_STMT(BPF_RET|BPF_K, SECCOMP_RET_ERRNO|EPERM)
static int restrict_siril(void) {
    struct sock_filter rules[] = {
        BPF_STMT(BPF_LD|BPF_W|BPF_ABS, offsetof(struct seccomp_data,nr)),
        REJECT_CALL(socket), REJECT_CALL(connect), REJECT_CALL(execve), REJECT_CALL(execveat),
        BPF_STMT(BPF_RET|BPF_K, SECCOMP_RET_ALLOW)
    };
    struct sock_fprog filter = {sizeof(rules)/sizeof(*rules), rules};
    return prctl(PR_SET_PDEATHSIG,SIGKILL,0,0,0) ||
           prctl(PR_SET_NO_NEW_PRIVS,1,0,0,0) ||
           prctl(PR_SET_SECCOMP,SECCOMP_MODE_FILTER,&filter);
}
#undef REJECT_CALL
