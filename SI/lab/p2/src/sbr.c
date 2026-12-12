#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <stdint.h>

#include "sbr.h"
#include "base.h"
#include "iengine.h"

/**
 * @file sbr.c
 * @brief Command-line front end: load BC/BH, run the engine, write the log.
 */

/* strip directory and extension: "pruebas/prueba1/BC-1.txt" -> "BC-1" */
static void file_stem(const char *path, char *out, size_t out_size)
{
    const char *sep = path;
    char *dot = NULL;

    for (const char *p = path; *p; p++)
        if (*p == '/' || *p == '\\')
            sep = p + 1;

    snprintf(out, out_size, "%s", sep);

    dot = strrchr(out, '.');
    if (dot)
        *dot = '\0';
}

/**
 * @brief Run the SBR-FC from the command line.
 *
 * Usage: sbr BC-file BH-file. The rule base is read first, then the fact
 * base; the inference trace is written to a salida-xxx.txt file in the
 * current directory, where xxx combines the BC and BH file stems.
 *
 * @param argc Argument count; must be 3.
 * @param argv Program name, BC path and BH path.
 * @return 0 on success, 1 on usage or input error.
 */
int main(int argc, char **argv)
{
    char bcb[256], bhb[256], outname[600];
    litbase_t lb = { 0 };
    rulebase_t rb = { 0 };
    factbase_t fb = { 0 };
    factbase_t solved_fb = { 0 };
    FILE *rulefile = NULL, *factfile = NULL, *outfile = NULL;
    float fc = 0.0f;
    int rc = 1;

    printf("ssii sbr by arf20\n");

    if (argc != 3) {
        fprintf(stderr, "usage: %s <bc file> <bh file>\n", argv[0]);
        return 1;
    }

    rulefile = fopen(argv[1], "r");
    if (!rulefile) {
        fprintf(stderr, "error opening %s: %s\n", argv[1], strerror(errno));
        goto cleanup;
    }

    factfile = fopen(argv[2], "r");
    if (!factfile) {
        fprintf(stderr, "error opening %s: %s\n", argv[2], strerror(errno));
        goto cleanup;
    }

    litbase_init(&lb);

    if (rulebase_read(&rb, &lb, rulefile) < 0) {
        fprintf(stderr, "error reading rules\n");
        goto cleanup;
    }

    if (factbase_read(&fb, &lb, factfile) < 0) {
        fprintf(stderr, "error reading facts\n");
        goto cleanup;
    }


    fclose(rulefile);
    rulefile = NULL;
    fclose(factfile);
    factfile = NULL;

    litbase_print(&lb);
    rulebase_print(&rb, &lb);
    factbase_print(&fb, &lb);
    printf("\n");

    /* output file name must identify the BC (rule base) and BH (fact base) */
    file_stem(argv[1], bcb, sizeof(bcb));
    file_stem(argv[2], bhb, sizeof(bhb));
    snprintf(outname, sizeof(outname), "salida-%s-%s.txt", bcb, bhb);

    outfile = fopen(outname, "w");
    if (!outfile) {
        fprintf(stderr, "error opening %s: %s\n", outname, strerror(errno));
        goto cleanup;
    }

    /* the output file is the Spanish deliverable; keep the guion wording */
    fprintf(outfile, "SBR-FC - sistemas basados en reglas con factores de certeza\n");
    fprintf(outfile, "BC: %s\n", argv[1]);
    fprintf(outfile, "BH: %s\n", argv[2]);
    fprintf(outfile, "Objetivo: %s\n\n",
        litbase_lookup_name(&lb, fb.fb_goal));
    fprintf(outfile, "Proceso de inferencia:\n\n");

    printf("backwards chaining...\n");
    fc = backwards_chaining(&rb, &fb, &solved_fb, &lb, outfile);

    fprintf(outfile, "\nObjetivo %s, FC=%.4f\n",
        litbase_lookup_name(&lb, solved_fb.fb_goal), fc);
    fclose(outfile);
    outfile = NULL;

    printf("result: cf=%.4f\n", fc);
    printf("output written to %s\n\n", outname);

    factbase_print(&solved_fb, &lb);

    rc = 0;

cleanup:
    if (rulefile)
        fclose(rulefile);
    if (factfile)
        fclose(factfile);
    if (outfile)
        fclose(outfile);

    litbase_free(&lb);
    rulebase_free(&rb);
    factbase_free(&fb);
    factbase_free(&solved_fb);

    return rc;
}
