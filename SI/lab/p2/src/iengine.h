#ifndef _IENGINE_H
#define _IENGINE_H

#include <stdio.h>

#include "base.h"

float backwards_chaining(const rulebase_t *rb, const factbase_t *ifb,
    factbase_t *fb, const litbase_t *lb, FILE *log);

#endif /* _IENGINE_H */
