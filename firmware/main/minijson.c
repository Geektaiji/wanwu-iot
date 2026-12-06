#include <string.h>
#include <stdlib.h>
#include <ctype.h>
#include "minijson.h"

static const char *skip_ws(const char *p)
{
    while (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') p++;
    return p;
}

/* 找到 "key" 后面（冒号之后）的值起点 */
static const char *find_val(const char *js, const char *key)
{
    if (!js || !key) return NULL;
    size_t kl = strlen(key);
    const char *p = js;
    while ((p = strchr(p, '"')) != NULL) {
        p++;
        if (strncmp(p, key, kl) == 0 && p[kl] == '"') {
            const char *q = skip_ws(p + kl + 1);
            if (*q == ':') return skip_ws(q + 1);
        }
        /* 跳过这个字符串字面量 */
        const char *e = p;
        while (*e && *e != '"') {
            if (*e == '\\' && e[1]) e++;
            e++;
        }
        if (!*e) break;
        p = e + 1;
    }
    return NULL;
}

bool mjson_str(const char *js, const char *key, char *out, size_t n)
{
    const char *v = find_val(js, key);
    if (!v || *v != '"') return false;
    v++;
    size_t i = 0;
    while (*v && *v != '"') {
        char c = *v++;
        if (c == '\\' && *v) {
            char c2 = *v++;
            switch (c2) {
            case 'n': c = '\n'; break;
            case 't': c = '\t'; break;
            case 'r': c = '\r'; break;
            case 'b': c = '\b'; break;
            case 'f': c = '\f'; break;
            case 'u':
                for (int k = 0; k < 4 && *v; k++) v++;
                c = '?';
                break;
            default: c = c2; break;
            }
        }
        if (i + 1 < n) out[i++] = c;
    }
    if (n) out[i] = 0;
    return true;
}

bool mjson_dbl(const char *js, const char *key, double *out)
{
    const char *v = find_val(js, key);
    if (!v) return false;
    if (*v != '-' && *v != '+' && !isdigit((unsigned char)*v)) return false;
    char *end = NULL;
    double d = strtod(v, &end);
    if (end == v) return false;
    if (out) *out = d;
    return true;
}

bool mjson_int(const char *js, const char *key, int *out)
{
    double d;
    if (!mjson_dbl(js, key, &d)) return false;
    if (out) *out = (int)d;
    return true;
}

bool mjson_bool(const char *js, const char *key, bool *out)
{
    const char *v = find_val(js, key);
    if (!v) return false;
    if (strncmp(v, "true", 4) == 0)  { if (out) *out = true;  return true; }
    if (strncmp(v, "false", 5) == 0) { if (out) *out = false; return true; }
    return false;
}
