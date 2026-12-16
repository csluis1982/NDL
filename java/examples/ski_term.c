/* A terminal for the SKI machine in ski.ndl.
 *
 * You type a lambda term; this program turns it into ski.ndl's codes, runs the machine
 * (ski.ndl compiled to C) and prints every step, from the lambda term to the answer.
 *
 *     ski> (\f x. f (f x)) g y
 *     ski> two = \f x. f (f x)
 *     ski> two two g y
 *
 * Start it with examples/ski_term.sh, which builds everything first.
 * By hand:  ski_term path/to/ski N   (ski = ski.ndl compiled with ndl compile and cc;
 *                                     N = its array size, the const N in ski.ndl)
 */
#define _POSIX_C_SOURCE 200809L   /* for popen */
#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* ---- the codes ski.ndl uses ---- */
enum { APP = 1, LAM = 2, S = 3, K = 4, I = 5, V0 = 10, LETTER = 20 };
#define ROOM 512         /* the most codes this terminal can handle */
static int room = 64;    /* the machine's array: N in ski.ndl */

/* ---- terms as the user writes them ---- */
enum Kind { VAR, APPLY, LAMBDA };
typedef struct Term { enum Kind kind; char name[32]; struct Term *a, *b; } Term;

static Term pool[8192];
static int used;
static const char *at;          /* where the parser is */
static char problem[200];       /* the first mistake found, or "" */

static Term *make(enum Kind k, const char *name, Term *a, Term *b) {
    if (used == (int)(sizeof pool / sizeof pool[0])) { strcpy(problem, "the term is too long"); return 0; }
    Term *t = &pool[used++];
    t->kind = k;
    snprintf(t->name, sizeof t->name, "%s", name ? name : "");
    t->a = a;
    t->b = b;
    return t;
}

static void fail(const char *msg) {
    if (!*problem) snprintf(problem, sizeof problem, "%s", msg);
}

static void skip(void) { while (isspace((unsigned char)*at)) at++; }

static int isLambda(void) { return *at == '\\' || !strncmp(at, "λ", strlen("λ")); }

static int name(char *out) {
    int n = 0;
    skip();
    if (!isalpha((unsigned char)*at) && *at != '_') return 0;
    while ((isalnum((unsigned char)*at) || *at == '_' || *at == '\'') && n < 31) out[n++] = *at++;
    out[n] = 0;
    return 1;
}

static Term *term(void);

/* \x y z. body   (the body reaches as far right as it can) */
static Term *lambda(void) {
    char names[16][32];
    int n = 0;
    at += *at == '\\' ? 1 : strlen("λ");
    while (n < 16 && name(names[n])) n++;
    skip();
    if (n == 0) { fail("after \\ write a name, as in \\x. x"); return 0; }
    if (*at != '.') { fail("after the names of a λ, write a dot, as in \\x. x"); return 0; }
    at++;
    Term *body = term();
    for (int i = n - 1; i >= 0 && body; i--) body = make(LAMBDA, names[i], body, 0);
    return body;
}

static Term *atom(void) {
    char nm[32];
    skip();
    if (*at == '(') {
        at++;
        Term *t = term();
        skip();
        if (*at != ')') { fail("a ( is missing its )"); return 0; }
        at++;
        return t;
    }
    if (isLambda()) return lambda();
    if (name(nm)) return make(VAR, nm, 0, 0);
    if (*at) {
        char msg[80];
        snprintf(msg, sizeof msg, "unexpected '%c'", *at);
        fail(msg);
    } else fail("the term ends too early");
    return 0;
}

/* f x y  is  (f x) y */
static Term *term(void) {
    Term *t = atom();
    for (;;) {
        skip();
        if (!t || !*at || *at == ')') return t;
        Term *u = atom();
        if (!u) return 0;
        t = make(APPLY, 0, t, u);
    }
}

/* ---- terms -> codes (de Bruijn numbers: V0 is the nearest λ) ---- */
static double codes[ROOM];
static int ncodes;

/* ---- definitions:  name = term, kept as codes ---- */
static struct { char name[32]; double codes[ROOM]; int n; } defs[64];
static int ndefs;

static int lookup(const char *nm) {
    for (int i = ndefs - 1; i >= 0; i--) if (!strcmp(defs[i].name, nm)) return i;
    return -1;
}

static void put(double c) {
    if (ncodes >= room - 8) {                 /* leave the machine some room to work */
        char msg[100];
        snprintf(msg, sizeof msg, "the term is too long for the machine (at most %d codes)", room - 8);
        fail(msg);
        return;
    }
    codes[ncodes++] = c;
}

static void encode(Term *t, const char **bound, int depth) {
    if (*problem) return;
    if (t->kind == APPLY) { put(APP); encode(t->a, bound, depth); encode(t->b, bound, depth); return; }
    if (t->kind == LAMBDA) {
        const char *inner[64];
        if (depth == 63) { fail("too many λs inside each other"); return; }
        memcpy(inner, bound, depth * sizeof *bound);
        inner[depth] = t->name;
        put(LAM);
        encode(t->a, inner, depth + 1);
        return;
    }
    for (int k = 0; k < depth; k++)
        if (!strcmp(bound[depth - 1 - k], t->name)) {
            if (k > 9) { fail("a variable is more than 10 λs away from its λ"); return; }
            put(V0 + k);
            return;
        }
    int d = lookup(t->name);                 /* a definition has no free variables, so it fits anywhere */
    if (d >= 0) { for (int i = 0; i < defs[d].n; i++) put(defs[d].codes[i]); return; }
    if (!strcmp(t->name, "S")) { put(S); return; }
    if (!strcmp(t->name, "K")) { put(K); return; }
    if (!strcmp(t->name, "I")) { put(I); return; }
    if (strlen(t->name) == 1 && islower((unsigned char)t->name[0])) { put(LETTER + t->name[0] - 'a'); return; }
    char msg[120];
    snprintf(msg, sizeof msg, "'%s' is not defined; free variables must be one letter, a to z", t->name);
    fail(msg);
}

/* ---- codes -> text, with λs named v1, v2, ... by how deep they are ---- */
static int pos;

static void show(const double *c, int n, int depth, char *out, size_t size) {
    if (pos >= n) { snprintf(out, size, "?"); return; }
    int x = (int)c[pos++];
    if (x == APP) {
        char *f = malloc(size), *y = malloc(size);
        show(c, n, depth, f, size);
        show(c, n, depth, y, size);
        int lf = !strncmp(f, "λ", strlen("λ")), ly = strchr(y, ' ') != 0;
        snprintf(out, size, "%s%s%s %s%s%s", lf ? "(" : "", f, lf ? ")" : "", ly ? "(" : "", y, ly ? ")" : "");
        free(f);
        free(y);
    } else if (x == LAM) {
        char *b = malloc(size);
        show(c, n, depth + 1, b, size);
        snprintf(out, size, "λv%d. %s", depth + 1, b);
        free(b);
    } else if (x == S || x == K || x == I) snprintf(out, size, "%c", "SKI"[x - S]);
    else if (x >= LETTER) snprintf(out, size, "%c", 'a' + x - LETTER);
    else if (x >= V0) snprintf(out, size, "v%d", depth - (x - V0));
    else snprintf(out, size, "?");
}

static void text(const double *c, int n, char *out, size_t size) {
    pos = 0;
    show(c, n, 0, out, size);
}

/* ---- running the machine ---- */
static const char *machine;
static long maxSteps = 1000;
static int quiet;

static void run(void) {
    char cmd[32768], line[65536], shown[16384] = "", now[16384];
    int n = snprintf(cmd, sizeof cmd, "'%s' --steps %ld program=-1", machine, maxSteps);
    for (int i = 0; i < ncodes; i++) n += snprintf(cmd + n, sizeof cmd - n, " 'given[%d]=%g'", i, codes[i]);
    FILE *p = popen(cmd, "r");
    if (!p || !fgets(line, sizeof line, p)) { printf("  cannot run the machine %s\n", machine); if (p) pclose(p); return; }

    /* the header names the columns */
    int col[ROOM], ncol = 0, stageCol = -1, k = 0;
    for (char *f = strtok(line, "\t\n"); f; f = strtok(0, "\t\n"), k++) {
        if (!strncmp(f, "code[", 5) && ncol < ROOM) col[ncol++] = k;
        if (!strcmp(f, "stage")) stageCol = k;
    }
    long step = 0;
    int stage = 0, last = 0;
    while (stage < 3 && fgets(line, sizeof line, p)) {
        double v[ROOM + 8];
        int nv = 0;
        for (char *f = strtok(line, "\t\n"); f && nv < ROOM + 8; f = strtok(0, "\t\n")) v[nv++] = atof(f);
        double c[ROOM];
        for (int i = 0; i < ncol; i++) c[i] = v[col[i]];
        stage = (int)v[stageCol];
        text(c, ncol, now, sizeof now);
        if (stage == 3) {
            printf("  %4ld  answer   %s\n", step, now);
        } else if (stage == 4) {
            if (!quiet || strcmp(now, shown)) printf("  %4ld  %-7s  %s\n", step, last == 1 ? "compile" : "run", now);
            printf("        stopped: the term no longer fits in the machine's %d codes\n", room);
        } else if (!quiet && strcmp(now, shown)) {
            printf("  %4ld  %-7s  %s\n", step, stage == 1 ? "compile" : "run", now);
        }
        strcpy(shown, now);
        last = stage;
        step++;
    }
    if (stage < 3) {
        if (quiet) printf("  %4ld  so far   %s\n", step - 1, shown);
        printf("        still going after %ld steps (it may never stop; :steps N allows more)\n", maxSteps);
    }
    pclose(p);
}

static void help(void) {
    puts("Type a lambda term and the SKI machine compiles it to S, K and I, then runs it.\n"
         "  \\x. body  or  λx. body      a function (\\x y. b is \\x. \\y. b)\n"
         "  f x y                       f applied to x, then to y\n"
         "  S K I                       the combinators themselves\n"
         "  a ... z                     free letters, which stand for themselves\n"
         "  name = term                 a definition, used in later terms\n"
         "  :defs   :steps N   :quiet   :help   :quit\n"
         "In the steps, λv1 is the outermost λ and v1 its variable, λv2 the next one in, and so on.\n"
         "Try:  (\\f x. f (f x)) g y      two = \\f x. f (f x)      two two g y      (\\x. x x) (\\x. x x)");
}

int main(int argc, char **argv) {
    char line[4096];
    machine = argc > 1 ? argv[1] : "./ski";
    if (argc > 2) room = atoi(argv[2]);
    if (room < 16 || room > ROOM) { fprintf(stderr, "the array size must be 16 to %d\n", ROOM); return 2; }
    puts("SKI terminal: lambda terms run on the NDL SKI machine (examples/ski.ndl). Type :help for help.");
    for (;;) {
        fputs("ski> ", stdout);
        fflush(stdout);
        if (!fgets(line, sizeof line, stdin)) { putchar('\n'); return 0; }
        line[strcspn(line, "\r\n")] = 0;
        at = line;
        skip();
        if (!*at || !strncmp(at, "--", 2)) continue;
        if (!strcmp(at, ":q") || !strcmp(at, ":quit")) return 0;
        if (!strcmp(at, ":help") || !strcmp(at, ":h")) { help(); continue; }
        if (!strcmp(at, ":quiet")) { quiet = !quiet; printf("  %s\n", quiet ? "only answers" : "every step"); continue; }
        if (!strncmp(at, ":steps", 6)) {
            long n = atol(at + 6);
            if (n > 0 && n <= 1000000) maxSteps = n;
            printf("  at most %ld steps\n", maxSteps);
            continue;
        }
        if (!strcmp(at, ":defs")) {
            if (!ndefs) puts("  nothing defined yet");
            for (int i = 0; i < ndefs; i++) printf("  %s\n", defs[i].name);
            continue;
        }
        if (*at == ':') { puts("  unknown command; :help lists them"); continue; }

        /* name = term ? */
        char nm[32] = "";
        const char *start = at;
        int isDef = 0;
        if (name(nm)) { skip(); if (*at == '=') { at++; isDef = 1; } else at = start; }
        problem[0] = 0;
        used = 0;                                 /* definitions are kept as codes, not as terms */
        Term *t = term();
        skip();
        if (t && *at) fail(*at == ')' ? "a ) has no (" : "unexpected text at the end");
        if (isDef && t && !*problem) {
            if (!strcmp(nm, "S") || !strcmp(nm, "K") || !strcmp(nm, "I")) fail("S, K and I cannot be redefined");
            else if (strlen(nm) == 1 && islower((unsigned char)nm[0])) fail("one-letter names are free letters; use a longer name");
        }
        ncodes = 0;
        if (t && !*problem) encode(t, 0, 0);       /* also checks a definition */
        if (*problem || !t) { printf("  mistake: %s\n", *problem ? problem : "nothing to run"); continue; }
        if (isDef) {
            if (ndefs == 64) { puts("  too many definitions"); continue; }
            snprintf(defs[ndefs].name, sizeof defs[ndefs].name, "%s", nm);
            memcpy(defs[ndefs].codes, codes, ncodes * sizeof *codes);
            defs[ndefs++].n = ncodes;
            printf("  %s defined (%d codes)\n", nm, ncodes);
            continue;
        }
        run();
    }
}
