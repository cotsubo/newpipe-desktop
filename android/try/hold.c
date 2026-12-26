// hold <process> <beginning of a thread's name> <ms>: stops that one thread for so long, once it has nothing
// to do (it waits for messages then, and holds nothing that the others wait for).
#define _GNU_SOURCE
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ptrace.h>
#include <sys/user.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_REALTIME, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

int main(int argc, char **argv) {
    char path[300], name[64];
    int tid = 0;
    if (argc != 4) return 2;
    snprintf(path, sizeof path, "/proc/%s/task", argv[1]);
    DIR *d = opendir(path);
    for (struct dirent *e; d && (e = readdir(d));) {
        if (e->d_name[0] == '.') continue;
        snprintf(path, sizeof path, "/proc/%s/task/%s/comm", argv[1], e->d_name);
        FILE *f = fopen(path, "r");
        if (f && fgets(name, sizeof name, f) && !strncmp(name, argv[2], strlen(argv[2]))) tid = atoi(e->d_name);
        if (f) fclose(f);
    }
    if (!tid) { puts("no such thread"); return 1; }
    if (ptrace(PTRACE_SEIZE, tid, 0, 0)) { perror("seize"); return 1; }
    for (int n = 0; n < 3000; n++) {
        int status;
        struct user_regs_struct r;
        ptrace(PTRACE_INTERRUPT, tid, 0, 0);
        if (waitpid(tid, &status, __WALL) != tid) { perror("wait"); return 1; }
        int asked = (status >> 16) == PTRACE_EVENT_STOP;
        if (asked && !ptrace(PTRACE_GETREGS, tid, 0, &r)
                && (r.orig_rax == 232 || r.orig_rax == 281 || r.orig_rax == 441)) {     // epoll_wait, …
            double from = now();
            usleep(atoi(argv[3]) * 1000);
            ptrace(PTRACE_DETACH, tid, 0, 0);
            printf("%.3f %.3f\n", from, now());
            return 0;
        }
        ptrace(PTRACE_CONT, tid, 0, asked ? 0 : WSTOPSIG(status));
        usleep(1000);
    }
    puts("it always has something to do");
    return 1;          // (the kernel lets go of it)
}
