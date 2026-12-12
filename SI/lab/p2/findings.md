# SBR-FC — findings and design notes (P2, Sistemas Inteligentes)

Working notes from reading `Guion-P2`, `P2.1-Fundamentos-Teoricos.pdf`, `Tema-5.pdf`,
`Ejercicios_Factores_Certeza_SSII-2.pdf` and the three `Prueba-*` PDFs.
Nothing in `src/` was modified.

---

## 0. Terminology

This practice is **not** fuzzy logic (lógica difusa / conjuntos difusos, Tema-5
slides 36-38, vagueness of predicates). It is **certainty factors** (factores de
certeza, MYCIN, slides 39-47). They are different theories; calling it "diffuse"
in the memoria or the cuestiones will read as a conceptual error. The three cases
are the CF combination rules.

---

## 1. Do we need to represent the inference tree in memory?

**No.** Rules + a fact base carrying FCs is enough.

The three cases are purely local operators. Nothing in them needs a node's
ancestors, siblings or position: the FC of a fact depends only on its own
sub-tree. And they are commutative and (away from the ±1 saturation edge, see
§5) associative — the slides require exactly that property. Consequence: the
value of the DAG can be computed by plain recursion, in any order, and cached:

- the rule base is already the graph (edges = literal appears as consequent /
  antecedent);
- the recursion stack is the only "tree" you need — it materialises one path at
  a time;
- the fact base doubles as the **memo table**: when `VERIFICAR(Meta)` finishes,
  store `FC(Meta)` in the BH; the next request for that literal returns the
  cached number. That is bottom-up tree evaluation without ever building the
  tree.
- Because every call explores **all** rules concluding `Meta` in one go, a
  memoised value is final; no later update is needed. That is what makes the
  "if contained, return its FC" shortcut safe.

Building an explicit tree would force duplicating shared sub-trees (a fact used
by several rules appears in several places), managing ownership/free, and you
would still need a literal→accumulator table for Case 2. More code, more bugs,
no benefit. The only tree you need is the drawing for the report, and even the
log falls out of the recursion for free with a depth parameter.

**Only real representational change:** the BH is no longer a set, it is a partial
function `literal → FC` (plus an input/derived flag if you want a nicer log).
Rules already carry `r_cert`; facts already have `f_cert` (but
`factbase_insert` never sets it, and there is no find/merge).

---

## 2. The three cases, precisely

Case 1 — combine the evidence of one antecedent (AND → min, OR → max), folded
over all its literals:

    FC(e1 y e2) = min{FC(e1), FC(e2)}
    FC(e1 o e2) = max{FC(e1), FC(e2)}

(min/max are associative, so folding n literals is fine; identity elements 1.0
for AND, -1.0 for OR.)

Case 2 — accumulate two independent derivations of the same hypothesis:

    c1 + c2*(1 - c1)                  si c1 >= 0 y c2 >= 0
    c1 + c2*(1 + c1)                  si c1 <= 0 y c2 <= 0
    (c1 + c2) / (1 - min{|c1|,|c2|})  si distinto signo

Case 3 — chain a rule with its antecedent:

    FC(h,e) = FC(regla) * max{0, FC(antecedente)}

The `max{0,·}` is the MYCIN rule "don't fire on negative evidence": if the
antecedent is unknown (0) or refuted (<0), the rule contributes nothing.

---

## 3. Adapted algorithm

This is what report section a) asks for: modify slide 14's VERIFICAR.

```
funcion ENCADENAMIENTO-HACIA-ATRAS-FC(BC, BH, Meta)
    devolver VERIFICAR-FC(BC, BH, Meta)

funcion VERIFICAR-FC(BC, BH, Meta)
    si Contenida(Meta, BH) entonces
        devolver FC(Meta, BH)                  // dato de entrada o ya inferido (memo)
    si EnProceso(Meta) entonces                // guarda anti-ciclos
        devolver 0
    MarcarEnProceso(Meta)
    CC = Equiparar(Consecuentes(BC), Meta)     // TODAS las reglas que concluyen Meta
    FCacum = 0
    mientras NoVacio(CC) hacer
        R = Resolver(CC); Eliminar(R, CC)      // el orden ya no importa
        FCant = EVALUAR-ANTECEDENTES(BC, BH, Antecedentes(R), Operador(R))
        FCregla = FC(R) * max{0, FCant}                        // Caso 3
        FCacum = COMBINAR-FC(FCacum, FCregla)                  // Caso 2
    fin mientras
    DesmarcarEnProceso(Meta)
    Anadir(Meta, FCacum, BH)                   // memoiza: valor final de este sub-arbol
    devolver FCacum

funcion EVALUAR-ANTECEDENTES(BC, BH, Lits, Op)
    FCant = (Op = y) ? 1 : -1
    para cada L en Lits hacer
        FCL = VERIFICAR-FC(BC, BH, L)
        FCant = (Op = y) ? min{FCant, FCL} : max{FCant, FCL}   // Caso 1
    fin para
    devolver FCant

funcion COMBINAR-FC(c1, c2)                    // Caso 2
    si c1 >= 0 y c2 >= 0 entonces devolver c1 + c2*(1 - c1)
    si c1 <= 0 y c2 <= 0 entonces devolver c1 + c2*(1 + c1)
    si 1 - min{|c1|,|c2|} < eps entonces devolver 0          // +1 contra -1
    devolver (c1 + c2) / (1 - min{|c1|,|c2|})
```

---

## 4. Semantics decisions (write these into the memoria)

- "No verificable" in the classical algorithm maps to **FC = 0**, not -1:
  0 means "no evidence either way" (MC = MI = 0). A literal absent from the BH
  with no rule concluding it returns 0. **This is also the answer to cuestiones
  Q6:** the missing fact B is used with FC = 0; the algebra absorbs it neutrally
  (in an OR it cannot help but doesn't hurt; in an AND `min = 0`, so the
  conjunction cannot be affirmed).
- If the fact is already in the BH you return its FC and do **not** explore
  rules for it. That is the direct translation of "si Contenida(Meta,BH)
  devolver Verdadero". Document it as such; it also kills cycles through input
  facts.
- Case 2 is applied **across the rules concluding a fact**, never across
  repeated visits (the memo guarantees a fact is evaluated once).
- ±1 edge: with c1 = +1 and c2 = -1 the formula is 0/0; return 0 (perfectly
  opposed certainties cancel). Away from that boundary the function is
  associative to ~1e-14 (checked over 200k random triples); exactly at
  saturation, accumulation order can matter — a known MYCIN degeneracy. Process
  rules in BC order and you are deterministic.
- Keep double (or float) throughout; `fmaxf(0.0f, ant)` for Case 3.

---

## 5. What this means for the current C code

The classic engine is close, but four things would silently produce wrong FC
results, and two are bugs even classically:

1. `verify()` is **AND-only**: `r_oper` is read but never used. For Prueba-1,
   R1 (h2 o h3) evaluated as AND gives FC(h1) = 0.645 instead of 0.66. You need
   `max` for OR.
2. `verify()` **stops at the first rule that proves the goal**
   (`while (... && !verified)`). With FCs that is wrong by construction: every
   rule concluding the goal must contribute via Caso 2. On Prueba-1 you'd get
   0.15 (R1 first) or 0.60 (R2 first) instead of 0.66.
3. `rulebase_remove()` is broken:
   `memmove(r, &r[1], &rb->rb_rules[size+1] - &r[1])` passes an **element
   count as the byte count** and reads one past the array. Must be
   `(rb->rb_rules_size - idx - 1) * sizeof(rule_t)`. It doesn't bite today only
   because the first rule always happens to verify; the moment a rule fails and
   the loop continues, `solve()` returns a corrupted struct.
4. `sbr.c` checks `if (!rulefile)` after opening `factfile` — a missing BH file
   segfaults instead of erroring.

Plus: `r_output` is `char` while literal ids are `int32_t` (and `iengine.c` uses
`uint8_t` — unify to `int32_t`); `factbase_insert` never sets `f_cert`; there is
no `factbase_find` / `factbase_merge`; and the compound-fact support in
`fact_t` (`f_oper`, `f_lits[32]`) is not in the spec — the guion's BH is one fact
per line, so simplify to literal + FC + derived flag.

---

## 6. Log format required by the guion

Comes straight out of the recursion with an indentation depth. For Prueba-1:

```
R3 (regla activada)
  Caso 1: h5 y h6, FC=0.60
  Caso 3: h3, FC=0.42
R4 (regla activada)
  Caso 3: h3, FC=-0.25
  Caso 2: h3, FC=0.2267
R1 (regla activada)
  Caso 1: h2 o h3, FC=0.30
  Caso 3: h1, FC=0.15
R2 (regla activada)
  Caso 3: h1, FC=0.60
  Caso 2: h1, FC=0.66
Objetivo h1, FC=0.66
```

---

## 7. Expected values (regression tests)

Validated against every worked example in the PDFs:

| Case | Result | Reference |
|---|---|---|
| Holmes (Tema-5) | robo = 0.71775 | matches the slide's 0.72 |
| Alien (ejercicios) | M = 0.45, V = 0.18 | matches the sheet exactly |
| Prueba-1 | h1 = 0.66 | |
| Prueba-2 (official BC) | ganaRM = 0.6246, ganaEST = -0.4617 | Real Madrid wins |
| Prueba-3 (official) | conductorCausa = 0.46 | |

Throwaway prototype that produced these numbers (pure Python, validates the
algebra only): `~/.hermes/cache/scratch/cf_proto.py`. Note: the scratch dir is
pruned after ~24 h idle — ask Hermes to copy it into the repo if you want to
keep it.

---

## 8. Data problems found in `pruebas/` (flagged, not fixed)

- `prueba2/rb.txt` does **not** match the official enunciado:
  - R3 should conclude `ganaRM` (file says `ganaEST`)
  - R4 should conclude `ganaEST` (file says `ganaRM`)
  - R5 needs `y visitanteRM` and concludes `ganaRM` (file omits the conjunct and
    says `ganaEST`)
  - R6 concludes `ganaEST` (file says `ganaRM`)

  With the current BC: ganaRM = 0.226, ganaEST = +0.099.
  With the official BC: ganaRM = 0.625, ganaEST = -0.462 — the sign of ganaEST
  flips, i.e. the "who wins" conclusion changes.

- `prueba2/fb.txt` is missing `localEST = 1` and `visitanteRM = 1`, which R5
  uses.

- `prueba3/fb.txt` says `conducido2o3horas` while R3's antecedent is
  `conduce2o3horas`, so R3 cannot fire and the result drops from 0.46 to 0.28.
  Also: "viajaba solo" makes `conductorNoViajaSolo` false; FC = 0 (as in the
  file) and FC = -1 give the same result because `max{0,·}` kills R5 either
  way — just justify the choice in the memoria.

---

## 9. Implementation status (done)

`src/` now implements SBR-FC with the design above; the classic bugs from §5 are
fixed.

Changes:

- `base.h`: `rule_t.r_output` is `int32_t` (was `char`); `fact_t` is
  `{literal, FC, derived}` (compound facts removed); added `cf_combine`
  (Caso 2), `factbase_find`, `factbase_merge`, `RULE_INPUTS_MAX`.
- `base.c`: `rulebase_remove` memmove fixed (size in bytes, no off-by-one);
  rule parser rewritten (single operator, mixed-operator and >32-antecedent
  errors, FC range check); fact parser reads `literal, FC=` per line and merges
  duplicate facts via Caso 2; all keywords are case-insensitive as the guion
  requires (`Si/Entonces/FC=/y/o/Objetivo`, rule prefix `R`/`r`); `%zu`
  formats; unused locals removed.
- `iengine.c/.h`: `VERIFICAR-FC` returns float, explores all rules concluding
  the goal, Caso 1 min/max (OR now handled), Caso 3 with `max(0, ·)`, Caso 2
  accumulation, memoisation in the BH, cycle guard, indented log with
  `Ri (regla activada)` / `Caso 1/2/3` lines.
- `sbr.c`: fixed the `!rulefile` check on the fact file; opens
  `salida-<BC>-<BH>.txt` (stem of both argument files) containing the BC/BH
  names, objective and inference log.

Comments and console messages are in English (terminology notes: CF = certainty
factor, BC = rule base, BH = fact base). The inference log written to the output
file keeps the Spanish wording the guion mandates (`Ri (regla activada)`,
`Caso N`, `Objetivo`), as noted in the `iengine.c` header comment.

Build: `make` -> zero warnings with `-Wall -pedantic`.

Test results (all match the reference values in §7):

    holmes.bc    + holmes.bh     FC=0.7178   OK  (0.71775)
    alien.bc     + alienM.bh     FC=0.4500   OK
    alien.bc     + alienV.bh     FC=0.1800   OK
    p2.bc        + p2RM.bh       FC=0.6246   OK  (official BC)
    p2.bc        + p2EST.bh      FC=-0.4617  OK  (official BC)
    p3.bc        + p3.bh         FC=0.4600   OK  (official formalization)
    edge (+1 vs -1)              FC=0.0000   OK  (0/0 guard)
    cycle (A->B->A)              FC=0.0000   OK  (terminates)
    duplicate input facts        FC=0.5800   OK  (0.3 + 0.4 via Caso 2)
    mixed-case keywords          FC=0.5000   OK  (`si`, `Y`, `ENTONCES`, `fc=`)

ASan/UBSan clean on all of the above and on the malformed-input paths (FC out
of range, missing BH file). `valgrind --leak-check=full` reports 0 bytes in use
at exit on the normal path and on the error paths (missing file, syntax error
mid-file, FC out of range); allocations are released by `litbase_free`,
`rulebase_free` and `factbase_free` from a single `cleanup:` block in `main`.

Input lines are read with `fgets` into a growing buffer instead of the POSIX
`getline`, so the sources also build for Windows: `x86_64-w64-mingw32-gcc
-Wall -pedantic` compiles clean and the resulting .exe was run under wine on LF
and CRLF files and on a line longer than the initial buffer.

The key functions carry Doxygen comments in English (`@file`, `@brief`,
`@param`, `@return`): `cf_combine`, `rulebase_read`, `factbase_read`,
`factbase_merge`, `verify`, `backwards_chaining` and `main`. Running doxygen
over `src/` reports no warnings; trivial helpers keep their one-line comments.
`make doc` regenerates the HTML documentation into `doc/doxygen/` using the
root `Doxyfile`, and rebuilds the three PDFs in `doc/` with pdflatex.

The §8 data issues are now corrected: `prueba2` uses the official BC/BH and
adds `fb-ganaEST.txt`; `prueba3` fixes the `conduce2o3horas` typo; and Prueba A
was created in `pruebas/pruebaA/`. Output files were generated in each prueba
directory (Prueba-1 -> 0.6600, Prueba-2 -> 0.6246 / -0.4617, Prueba-3 ->
0.4600, Prueba-A -> 0.6578).

## 10. Report and remaining work

The report is `doc/Practica2-informe.tex` with the compiled
`doc/Practica2-informe.pdf` (16 pages, Spanish, article class, TikZ only for the
inference networks). Before submitting, fill `\nombreAlumno` and `\subgrupo` at
the top of the .tex (`\fechaEntrega` defaults to `\today`).

The questionnaire is `doc/Practica2-Cuestiones.tex` with the compiled
`doc/Practica2-Cuestiones.pdf` (3 pages, answers to the six questions with the
same FC criteria as the engine). The usage manual is
`doc/Practica2-Manual.tex` with `doc/Practica2-Manual.pdf` (build, run, input
formats and output explained briefly).

Remaining deliverables: the Windows executable, and assembling the final
12-file set.
