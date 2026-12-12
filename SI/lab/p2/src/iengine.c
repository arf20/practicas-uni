#include "iengine.h"
#include "base.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>

/**
 * @file iengine.c
 * @brief Backward-chaining inference engine with certainty factors (CFs).
 *
 * Adaptation of the classical VERIFICAR procedure (P2.1, slide 14): instead
 * of returning true/false, every fact carries a CF in [-1, 1] and verifying
 * a goal returns its CF (0 = no evidence for or against).
 *
 * The three combination cases are:
 *
 *   Case 1 (antecedents): min for conjunction, max for disjunction
 *   Case 2 (same hypothesis through several rules):
 *       c1 + c2*(1 - c1)                 if c1, c2 >= 0
 *       c1 + c2*(1 + c1)                 if c1, c2 <= 0
 *       (c1 + c2)/(1 - min{|c1|,|c2|})   if opposite signs
 *   Case 3 (chaining): CF(rule) * max(0, CF(antecedent))
 *
 * The inference network is never built in memory: the recursion over the BC
 * (rule base) plays the role of the tree, and the BH (fact base) memoises
 * the CF of every literal already evaluated.
 *
 * The inference log written to the output file keeps the Spanish wording
 * required by the guion ("regla activada", "Caso N", "Objetivo"); everything
 * else in the program is in English.
 */

typedef struct {
    const rulebase_t *ie_rb;
    const litbase_t  *ie_lb;
    factbase_t       *ie_fb;
    FILE             *ie_log;
    uint8_t          *ie_visiting;  /* anti-cycle marks, indexed by literal */
} iengine_t;

static void log_indent(const iengine_t *ie, int depth)
{
    if (!ie->ie_log)
        return;

    for (int i = 0; i < depth; i++)
        fputs("  ", ie->ie_log);
}

static void log_antecedent(FILE *f, const rule_t *r, const litbase_t *lb)
{
    for (unsigned int i = 0; i < r->r_inputs_size; i++) {
        fputs(litbase_lookup_name(lb, r->r_inputs[i]), f);
        if (i < r->r_inputs_size - 1)
            fputs(r->r_oper == OPER_AND ? " y " : " o ", f);
    }
}

/* Case 1: combine one antecedent literal with the accumulated evidence */
static float combine_antecedent(const rule_t *r, float fc_acum, float fc_lit)
{
    if (r->r_oper == OPER_AND)
        return fminf(fc_acum, fc_lit);
    else
        return fmaxf(fc_acum, fc_lit);
}

/**
 * @brief Verify a goal and return its certainty factor.
 *
 * FC version of the classical VERIFICAR procedure. If @p goal is already in
 * the fact base (input data or a memoised result) its FC is returned.
 * Otherwise every rule whose consequent is @p goal is evaluated: the
 * antecedent is combined with Case 1 (min for AND, max for OR), the rule CF
 * with Case 3 and the contributions with Case 2. The final value is stored in
 * the fact base so that shared sub-goals are only computed once.
 *
 * A cycle (the goal is already being verified higher up the recursion) is cut
 * by returning 0, and the trace is written to @c ie->ie_log when it is not
 * NULL.
 *
 * @param ie    Engine state (rule base, fact base, log stream, cycle marks).
 * @param goal  Literal to verify.
 * @param depth Current recursion depth, used only to indent the log.
 * @return Certainty factor of @p goal in [-1, 1]; 0 means no evidence.
 */
static float verify(iengine_t *ie, int32_t goal, int depth)
{
    const char *name = litbase_lookup_name(ie->ie_lb, goal);
    ssize_t idx = factbase_find(ie->ie_fb, goal);
    float fc_acum = 0.0f;
    int n_rules = 0;

    /* fact already known: input data or memoised result of this sub-tree */
    if (idx >= 0) {
        log_indent(ie, depth);
        if (ie->ie_log)
            fprintf(ie->ie_log, "%s, FC=%.4f (%s)\n", name,
                ie->ie_fb->fb_facts[idx].f_cert,
                ie->ie_fb->fb_facts[idx].f_derived ? "inferido" : "hecho inicial");
        return ie->ie_fb->fb_facts[idx].f_cert;
    }

    /* a rule that depends on itself cannot support the hypothesis */
    if (ie->ie_visiting[goal]) {
        log_indent(ie, depth);
        if (ie->ie_log)
            fprintf(ie->ie_log, "%s, FC=0.0000 (ciclo)\n", name);
        return 0.0f;
    }
    ie->ie_visiting[goal] = 1;

    /* every rule with this literal as consequent contributes (Case 2) */
    for (size_t i = 0; i < ie->ie_rb->rb_rules_size; i++) {
        const rule_t *r = &ie->ie_rb->rb_rules[i];
        float fc_ant, fc_reg;

        if (r->r_output != goal)
            continue;

        log_indent(ie, depth);
        if (ie->ie_log)
            fprintf(ie->ie_log, "R%zu (regla activada)\n", r->r_id);

        /* antecedent evidence: min (AND) or max (OR), see Case 1 */
        fc_ant = r->r_oper == OPER_AND ? 1.0f : -1.0f;
        for (unsigned int j = 0; j < r->r_inputs_size; j++)
            fc_ant = combine_antecedent(r, fc_ant,
                verify(ie, r->r_inputs[j], depth + 1));

        if (ie->ie_log && r->r_inputs_size > 1) {
            log_indent(ie, depth);
            fprintf(ie->ie_log, "Caso 1: ");
            log_antecedent(ie->ie_log, r, ie->ie_lb);
            fprintf(ie->ie_log, ", FC=%.4f\n", fc_ant);
        }

        /* Case 3: propagate the antecedent certainty through the rule */
        fc_reg = fc_ant > 0.0f ? r->r_cert * fc_ant : 0.0f;
        if (ie->ie_log) {
            log_indent(ie, depth);
            fprintf(ie->ie_log, "Caso 3: %s, FC=%.4f%s\n", name, fc_reg,
                fc_ant <= 0.0f ? " (no se dispara)" : "");
        }

        /* Case 2: accumulate this rule with the previous ones */
        fc_acum = cf_combine(fc_acum, fc_reg);
        if (ie->ie_log && n_rules > 0) {
            log_indent(ie, depth);
            fprintf(ie->ie_log, "Caso 2: %s, FC=%.4f\n", name, fc_acum);
        }
        n_rules++;
    }

    if (ie->ie_log && n_rules == 0) {
        log_indent(ie, depth);
        fprintf(ie->ie_log, "%s, FC=0.0000 (sin reglas)\n", name);
    }

    ie->ie_visiting[goal] = 0;
    factbase_insert(ie->ie_fb, goal, fc_acum, 1);

    return fc_acum;
}

/**
 * @brief Run backward chaining for the goal stored in the fact base.
 *
 * The input fact base is cloned into @p fb, then VERIFICAR-FC is called on
 * its objective. The engine allocates only its cycle-mark array, which it
 * releases before returning; the caller remains responsible for the fact
 * bases and the rule base.
 *
 * @param rb  Rule base (BC).
 * @param ifb Input fact base (BH); its objective is the goal.
 * @param fb  Output fact base; receives a copy of @p ifb plus inferred facts.
 * @param lb  Literal table, used for names in the log.
 * @param log Trace stream, or NULL to disable the log.
 * @return Certainty factor of the goal in [-1, 1].
 */
float backwards_chaining(const rulebase_t *rb, const factbase_t *ifb,
    factbase_t *fb, const litbase_t *lb, FILE *log)
{
    iengine_t ie = { 0 };
    float fc = 0.0f;

    factbase_clone(fb, ifb);

    ie.ie_rb = rb;
    ie.ie_lb = lb;
    ie.ie_fb = fb;
    ie.ie_log = log;
    ie.ie_visiting = calloc(lb->lb_lits_size, sizeof(uint8_t));

    if (!ie.ie_visiting) {
        fprintf(stderr, "error allocating inference engine state\n");
        exit(1);
    }

    fc = verify(&ie, fb->fb_goal, 0);

    free(ie.ie_visiting);

    return fc;
}
