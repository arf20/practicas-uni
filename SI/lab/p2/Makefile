PROJECT := sbr
BINARY := $(PROJECT)
CC := gcc
CFLAGS := -Wall -pedantic -g
LDFLAGS := -lm -g

SRC := $(wildcard src/*.c)
HDR := $(wildcard src/*.h)
OBJ := $(patsubst %.c,%.o,$(SRC))

DOC_DIR := doc/doxygen
LATEX := pdflatex
LATEXFLAGS := -interaction=batchmode -halt-on-error
TEXDOCS := Practica2-informe Practica2-Cuestiones Practica2-Manual

all: $(BINARY)

$(BINARY): $(OBJ)
	$(CC) -o $(BINARY) $(OBJ) $(LDFLAGS)

%.o: %.c $(HDR)
	$(CC) -o $@ -c $(CFLAGS) $<

.PHONY: clean doc
clean:
	rm -f $(BINARY) src/*.o

doc:
	doxygen Doxyfile
	cd doc && for f in $(TEXDOCS); do \
		echo "compiling $$f.tex"; \
		$(LATEX) $(LATEXFLAGS) $$f.tex > /dev/null 2>&1 && \
		$(LATEX) $(LATEXFLAGS) $$f.tex > /dev/null 2>&1 || exit 1; \
	done
	@echo "documentation generated in $(DOC_DIR)/index.html and doc/*.pdf"

