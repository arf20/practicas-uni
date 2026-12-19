# PPC — Resúmenes de teoría (LaTeX + PDF)

Resúmenes de estudio de los temas de teoría de Programación para las Comunicaciones,
en español, orientados al examen tipo test. Cada tema es un `.tex` independiente que
incluye `ppc-style.tex` (misma carpeta) y compila con `pdflatex` dos veces.

| Fichero | Contenido | Páginas |
|---|---|---|
| `resumen-tema0.pdf` | Tema 0: presentación de la asignatura (temario, prácticas, evaluación) | 2 |
| `resumen-tema1.pdf` | Tema 1: introducción a la programación en red (arquitecturas, proxies, RPC/RMI, servicios web, seguridad) | 5 |
| `resumen-tema2.pdf` | Tema 2: sockets BSD (UDP, TCP, concurrencia, DNS, modelos de E/S, opciones, IPv6) | 8 |
| `resumen-tema3.pdf` | Tema 3: serialización (XML, namespaces, DTD, XSD, SAX/DOM, JSON y comparación) | 7 |
| `resumen-tema4.pdf` | Tema 4: servicios seguros (criptografía, X.509, PKCS, Java/JCA-JCE-JSSE, OpenSSL, TSP/OCSP) | 7 |
| `resumen-tema5.pdf` | Tema 5: servicios en red (correo, LDAP/JNDI, REST, MQTT) | 7 |
| `resumen-global-examen.pdf` | Repaso global según `PPC-examen.txt`: los 12 puntos comentados + las 4 preguntas escritas | 7 |

Cada tema termina con una sección de preguntas típicas de examen (con respuesta corta)
y una chuleta de una página.

Compilación:

    for f in resumen-*.tex; do pdflatex -interaction=nonstopmode -halt-on-error "$f"; pdflatex -interaction=nonstopmode -halt-on-error "$f"; done
