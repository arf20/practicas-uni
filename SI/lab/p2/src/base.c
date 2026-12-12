#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <errno.h>
#include <math.h>
#include <stdint.h>

#include "base.h"

/**
 * @file base.c
 * @brief Knowledge representation: literal table, rule base (BC) and fact base (BH).
 *
 * Certainty factors (CFs) are stored in rule_t.r_cert and fact_t.f_cert.
 * The parser accepts the keywords "Si", "Entonces", "FC=", "y", "o" and
 * "Objetivo" in any case; literal names remain case-sensitive.
 */

/**
 * @brief Combine two certainty factors for the same hypothesis (Case 2).
 *
 * Both positive: c1 + c2*(1 - c1); both negative: c1 + c2*(1 + c1);
 * opposite signs: (c1 + c2) / (1 - min{|c1|, |c2|}). The last case would
 * divide by zero when combining +1 with -1 (perfectly opposed certainties),
 * so it returns 0 there.
 *
 * @param c1 First certainty factor, in [-1, 1].
 * @param c2 Second certainty factor, in [-1, 1].
 * @return Combined certainty factor in [-1, 1].
 */
float cf_combine(float c1, float c2)
{
    if (c1 >= 0.0f && c2 >= 0.0f)
        return c1 + c2 * (1.0f - c1);

    if (c1 <= 0.0f && c2 <= 0.0f)
        return c1 + c2 * (1.0f + c1);

    /* +1 against -1: both certainties cancel, avoid 0/0 */
    if (1.0f - fminf(fabsf(c1), fabsf(c2)) < 1e-6f)
        return 0.0f;

    return (c1 + c2) / (1.0f - fminf(fabsf(c1), fabsf(c2)));
}

/* parse a certainty factor, must be a number in [-1, 1] */
static int parse_cert(const char *str, float *cert)
{
    char *end = NULL;
    float val = strtof(str, &end);

    if (end == str || !isfinite(val))
        return -1;

    while (*end == ' ' || *end == '\t' || *end == '\r' || *end == '\n')
        end++;

    if (*end != '\0' || val < -1.0f || val > 1.0f)
        return -1;

    *cert = val;
    return 0;
}

/*
 * The file keywords ("Si", "Entonces", "FC=", "y", "o", "Objetivo") are not
 * case sensitive, literal names are.
 */
static int strncmp_ci(const char *a, const char *b, size_t n)
{
    for (size_t i = 0; i < n; i++) {
        int ca = tolower((unsigned char)a[i]);
        int cb = tolower((unsigned char)b[i]);

        if (ca != cb)
            return ca - cb;
        if (ca == '\0')
            return 0;
    }

    return 0;
}

static int str_eq_ci(const char *a, const char *b)
{
    size_t la = strlen(a), lb = strlen(b);

    return la == lb && strncmp_ci(a, b, la) == 0;
}

static char *strstr_ci(char *haystack, const char *needle)
{
    size_t nlen = strlen(needle);

    for (char *p = haystack; *p; p++)
        if (strncmp_ci(p, needle, nlen) == 0)
            return p;

    return NULL;
}

/*
 * Read a line of any length using only standard C (fgets + realloc).
 * Same behaviour as getline(): includes the newline if present and returns
 * the number of bytes read, or -1 on end of file/error.
 */
static ssize_t read_line(char **line, size_t *size, FILE *f)
{
    size_t len = 0;

    if (!*line || *size == 0) {
        *size = 128;
        *line = malloc(*size);
        if (!*line)
            return -1;
    }

    (*line)[0] = '\0';

    while (fgets(*line + len, (int)(*size - len), f)) {
        len += strlen(*line + len);

        if (len > 0 && (*line)[len - 1] == '\n')
            return (ssize_t)len;

        if (len + 1 < *size)
            return (ssize_t)len;

        char *aux = realloc(*line, *size * 2);
        if (!aux)
            return -1;

        *line = aux;
        *size *= 2;
    }

    return len > 0 ? (ssize_t)len : -1;
}

void litbase_init(litbase_t *lb)
{
    lb->lb_lits_size = 0;
    lb->lb_lits = NULL;
}

int32_t litbase_lit(litbase_t *lb, const char *lname)
{
    int32_t lid = litbase_lookup_id(lb, lname);
    if (lid != -1)
        return lid;
    
    lb->lb_lits_size++;
    lb->lb_lits = realloc(lb->lb_lits, lb->lb_lits_size * sizeof(lit_t));
    lb->lb_lits[lb->lb_lits_size-1].l_id = lb->lb_lits_size - 1;
    lb->lb_lits[lb->lb_lits_size-1].l_name = strdup(lname);

    return (int32_t)(lb->lb_lits_size - 1);
}

const char *litbase_lookup_name(const litbase_t *lb, int32_t lid)
{
    if (lid >= 0 && (size_t)lid < lb->lb_lits_size)
        return lb->lb_lits[lid].l_name;
    else return NULL;
}

int32_t litbase_lookup_id(const litbase_t *lb, const char *lname)
{
    for (size_t i = 0; i < lb->lb_lits_size; i++)
        if (strcmp(lb->lb_lits[i].l_name, lname) == 0)
            return lb->lb_lits[i].l_id;
    return -1;
}

void litbase_print(const litbase_t *lb)
{
    printf("literals[%zu]\n", lb->lb_lits_size);
    for (size_t i = 0; i < lb->lb_lits_size; i++)
        printf(" %d: %s\n", lb->lb_lits[i].l_id, lb->lb_lits[i].l_name);
}

void litbase_free(litbase_t *lb)
{
    for (size_t i = 0; i < lb->lb_lits_size; i++)
        free(lb->lb_lits[i].l_name);

    free(lb->lb_lits);
    lb->lb_lits = NULL;
    lb->lb_lits_size = 0;
}


void rulebase_init(rulebase_t *rb)
{
    rb->rb_rules_size = 0;
    rb->rb_rules = NULL;
}

void rulebase_insert(rulebase_t *rb, const rule_t *r)
{
    rb->rb_rules = realloc(rb->rb_rules, (rb->rb_rules_size + 1) * sizeof(rule_t));
    rb->rb_rules[rb->rb_rules_size++] = *r;
}

void rulebase_remove(rulebase_t *rb, const rule_t *r)
{
    ptrdiff_t idx = r - rb->rb_rules;

    if (idx < 0 || (size_t)idx >= rb->rb_rules_size)
        return;

    memmove(rb->rb_rules + idx, rb->rb_rules + idx + 1,
        (rb->rb_rules_size - idx - 1) * sizeof(rule_t));
    rb->rb_rules_size--;
}

/**
 * @brief Read a rule base (BC) from a text file.
 *
 * Expected format: a rule count, then one line per rule
 * "Ri: Si <antecedents> Entonces <consequent>, FC=<value>". Keywords are
 * case-insensitive; the antecedent uses a single operator ("y" or "o") and
 * the consequent is one literal. Literal names are registered in @p lb.
 *
 * @param rb Rule base to fill; it must be empty.
 * @param lb Literal table shared with the fact base.
 * @param f  Open input stream.
 * @return Number of rules read, or -1 on read/syntax error.
 */
ssize_t rulebase_read(rulebase_t *rb, litbase_t *lb, FILE *f)
{
    const char *begtoken = ": Si ", *endtoken = " Entonces ", *cftoken = ", FC=";
    char *line = NULL;
    size_t len = 0;
    ssize_t nread = 0;

    if ((nread = read_line(&line, &len, f)) < 0) {
        fprintf(stderr, "error reading: %s\n", strerror(errno));
        return -1;
    }

    rb->rb_rules_size = strtoll(line, NULL, 10);
    rb->rb_rules = malloc(rb->rb_rules_size * sizeof(rule_t));
    memset(rb->rb_rules, 0, rb->rb_rules_size * sizeof(rule_t));

    for (size_t i = 0; i < rb->rb_rules_size; i++) {
        rule_t *r = &rb->rb_rules[i];
        char *sep = NULL, *lits = NULL, *end = NULL, *out = NULL, *cf = NULL;
        const char *opstr = NULL, *altop = NULL;
        char *lit = NULL;

        if ((nread = read_line(&line, &len, f)) < 0) {
            fprintf(stderr, "error reading: %s\n", strerror(errno));
            goto error;
        }

        line[strcspn(line, "\r\n")] = '\0';

        /* check rule id prefix R */
        if (line[0] != 'R' && line[0] != 'r') {
            fprintf(stderr, "syntax error on line %zu: rid not prefixed by 'R'\n", i);
            goto error;
        }

        r->r_id = strtoll(&line[1], &sep, 10);

        /* check separator */
        if (strncmp_ci(sep, begtoken, strlen(begtoken)) != 0) {
            fprintf(stderr, "syntax error on line %zu: rid not followed by ': Si '\n",
                i);
            goto error;
        }

        lits = sep + strlen(begtoken);

        /* split antecedent from consequent */
        end = strstr_ci(lits, endtoken);
        if (!end) {
            fprintf(stderr,
                "syntax error on line %zu: antecedent not followed by ' Entonces '\n",
                i);
            goto error;
        }
        *end = '\0';
        out = end + strlen(endtoken);

        cf = strstr_ci(out, cftoken);
        if (!cf) {
            fprintf(stderr,
                "syntax error on line %zu: output literal not followed by ', FC='\n",
                i);
            goto error;
        }
        *cf = '\0';

        if (lits[0] == '\0' || out[0] == '\0') {
            fprintf(stderr,
                "syntax error on line %zu: empty antecedent or consequent\n", i);
            goto error;
        }

        /* one operator for the whole antecedent */
        if ((sep = strstr_ci(lits, " y "))) {
            r->r_oper = OPER_AND;
            opstr = " y ";
            altop = " o ";
        } else if ((sep = strstr_ci(lits, " o "))) {
            r->r_oper = OPER_OR;
            opstr = " o ";
            altop = " y ";
        } else {
            r->r_oper = OPER_AND;
        }

        if (opstr && strstr_ci(lits, altop)) {
            fprintf(stderr,
                "syntax error on line %zu: mixed operators not supported\n", i);
            goto error;
        }

        /* read antecedent literals */
        r->r_inputs_size = 0;
        lit = lits;
        while (1) {
            char *next = opstr ? strstr_ci(lit, opstr) : NULL;

            if (r->r_inputs_size >= RULE_INPUTS_MAX) {
                fprintf(stderr, "syntax error on line %zu: too many antecedents\n",
                    i);
                goto error;
            }

            if (next)
                *next = '\0';

            r->r_inputs[r->r_inputs_size++] = litbase_lit(lb, lit);

            if (!next)
                break;

            lit = next + strlen(opstr);
        }

        /* store output literal and rule certainty factor */
        r->r_output = litbase_lit(lb, out);

        if (parse_cert(cf + strlen(cftoken), &r->r_cert) < 0) {
            fprintf(stderr, "syntax error on line %zu: invalid FC\n", i);
            goto error;
        }
    }

    free(line);
    return rb->rb_rules_size;

error:
    free(rb->rb_rules);
    rb->rb_rules = NULL;
    rb->rb_rules_size = 0;
    free(line);
    return -1;
}

void rulebase_print(const rulebase_t *rb, const litbase_t *lb)
{
    printf("rules[%zu]:\n", rb->rb_rules_size);
    for (size_t i = 0; i < rb->rb_rules_size; i++) {
        printf(" r%zu: if ", rb->rb_rules[i].r_id);

        for (unsigned int j = 0; j < rb->rb_rules[i].r_inputs_size; j++) {
            printf("%s", litbase_lookup_name(lb, rb->rb_rules[i].r_inputs[j]));
            if (j < rb->rb_rules[i].r_inputs_size - 1)
                printf(" %c ", "^|"[rb->rb_rules[i].r_oper]);
        }
        printf(" -> %s, cf=%f\n",
            litbase_lookup_name(lb, rb->rb_rules[i].r_output),
            rb->rb_rules[i].r_cert);
    }
}

void rulebase_free(rulebase_t *rb)
{
    free(rb->rb_rules);
    rb->rb_rules = NULL;
    rb->rb_rules_size = 0;
}

ssize_t factbase_find(const factbase_t *fb, int32_t l)
{
    for (size_t i = 0; i < fb->fb_facts_size; i++)
        if (fb->fb_facts[i].f_lit == l)
            return (ssize_t)i;

    return -1;
}

void factbase_insert(factbase_t *fb, int32_t l, float cert, int derived)
{
    fb->fb_facts_size++;
    fb->fb_facts = realloc(fb->fb_facts, fb->fb_facts_size * sizeof(fact_t));
    fb->fb_facts[fb->fb_facts_size - 1].f_lit = l;
    fb->fb_facts[fb->fb_facts_size - 1].f_cert = cert;
    fb->fb_facts[fb->fb_facts_size - 1].f_derived = derived;
}

/**
 * @brief Insert a fact or accumulate its certainty if it already exists.
 *
 * Uses Case 2 (cf_combine) so that two input lines for the same literal are
 * combined rather than duplicated. The derived flag is only set when the fact
 * is new; an existing input fact keeps its origin.
 *
 * @param fb      Fact base.
 * @param l       Literal id.
 * @param cert    Certainty factor to add, in [-1, 1].
 * @param derived 0 for input data, 1 for an inferred fact.
 */
void factbase_merge(factbase_t *fb, int32_t l, float cert, int derived)
{
    ssize_t idx = factbase_find(fb, l);

    if (idx < 0) {
        factbase_insert(fb, l, cert, derived);
        return;
    }

    /* Case 2: the same fact stated twice combines its certainty (CF) */
    fb->fb_facts[idx].f_cert = cf_combine(fb->fb_facts[idx].f_cert, cert);
}

/**
 * @brief Read a fact base (BH) from a text file.
 *
 * Expected format: a fact count, one "literal, FC=<value>" line per fact,
 * the keyword "Objetivo" and the goal literal. Repeated facts are merged
 * with Case 2 instead of being stored twice.
 *
 * @param fb Fact base to fill; it must be empty.
 * @param lb Literal table shared with the rule base.
 * @param f  Open input stream.
 * @return Number of distinct facts stored, or -1 on read/syntax error.
 */
int factbase_read(factbase_t *fb, litbase_t *lb, FILE *f)
{
    const char *endtoken = ", FC=";
    char *line = NULL;
    size_t len = 0;
    ssize_t nread = 0;
    size_t nfacts = 0;

    if ((nread = read_line(&line, &len, f)) < 0) {
        fprintf(stderr, "error reading: %s\n", strerror(errno));
        return -1;
    }

    nfacts = strtoll(line, NULL, 10);
    fb->fb_facts_size = 0;
    fb->fb_facts = NULL;

    for (size_t i = 0; i < nfacts; i++) {
        char *sep = NULL;
        float cert = 0.0f;

        if ((nread = read_line(&line, &len, f)) < 0) {
            fprintf(stderr, "error reading: %s\n", strerror(errno));
            goto error;
        }

        line[strcspn(line, "\r\n")] = '\0';

        sep = strstr_ci(line, endtoken);
        if (!sep || sep == line) {
            fprintf(stderr,
                "syntax error on fact %zu: fact not followed by ', FC='\n", i);
            goto error;
        }
        *sep = '\0';

        if (parse_cert(sep + strlen(endtoken), &cert) < 0) {
            fprintf(stderr, "syntax error on fact %zu: invalid FC\n", i);
            goto error;
        }

        /* repeated facts accumulate their certainty (Case 2) */
        factbase_merge(fb, litbase_lit(lb, line), cert, 0);
    }

    /* read objective end token */
    if ((nread = read_line(&line, &len, f)) < 0) {
        fprintf(stderr, "error reading: %s\n", strerror(errno));
        goto error;
    }

    line[strcspn(line, "\r\n")] = '\0';

    if (!str_eq_ci(line, "Objetivo")) {
        fprintf(stderr, "syntax error: 'Objetivo' expected: '%s'\n", line);
        goto error;
    }

    /* read objective */
    if ((nread = read_line(&line, &len, f)) < 0) {
        fprintf(stderr, "error reading: %s\n", strerror(errno));
        goto error;
    }

    line[strcspn(line, "\r\n")] = '\0';
    if (line[0] == '\0') {
        fprintf(stderr, "syntax error: empty objective\n");
        goto error;
    }

    fb->fb_goal = litbase_lit(lb, line);

    free(line);
    return fb->fb_facts_size;

error:
    free(fb->fb_facts);
    fb->fb_facts = NULL;
    fb->fb_facts_size = 0;
    free(line);
    return -1;
}

void factbase_print(const factbase_t *fb, const litbase_t *lb)
{
    printf("facts[%zu]:\n", fb->fb_facts_size);
    for (size_t i = 0; i < fb->fb_facts_size; i++) {
        printf(" f: %s, cf=%f%s\n",
            litbase_lookup_name(lb, fb->fb_facts[i].f_lit),
            fb->fb_facts[i].f_cert,
            fb->fb_facts[i].f_derived ? " (inferred)" : "");
    }
    printf(" goal: %s\n", litbase_lookup_name(lb, fb->fb_goal));
}

void factbase_clone(factbase_t *ofb, const factbase_t *ifb)
{
    ofb->fb_goal = ifb->fb_goal;
    ofb->fb_facts_size = ifb->fb_facts_size;
    if (ofb->fb_facts)
        ofb->fb_facts = realloc(ofb->fb_facts, ifb->fb_facts_size * sizeof(fact_t));
    else
        ofb->fb_facts = malloc(ifb->fb_facts_size * sizeof(fact_t));
    if (ifb->fb_facts_size > 0)
        memcpy(ofb->fb_facts, ifb->fb_facts, ifb->fb_facts_size * sizeof(fact_t));
}

void factbase_free(factbase_t *fb)
{
    free(fb->fb_facts);
    fb->fb_facts = NULL;
    fb->fb_facts_size = 0;
}
