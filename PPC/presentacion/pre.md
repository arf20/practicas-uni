# presentacion

## estructura

### parte 1

#### 1. Contexto y problema que resuelven: Necesidad de delegar autorización sin compartir credenciales y evolución hacia la identidad federada.

necesidad de autorizar sistemas/aplicaciones a acceder a información limitada y compartimentalizada sin compartir credenciales.
necesidad de extender la autorización a distintos dominios

#### 2. Diferencia entre OAuth 2.0 y OpenID Connect: Autorización frente a autenticación/identidad, y relación de OIDC como capa construida sobre OAuth 2.0.

 - oauth: autorización
 - OIDC: autenticación/identidad

OIDC es construido sobre OAuth.

OAuth provee aplicación de un access token con que acceder a informacion. OIDC provee una identidad (id token) mas el access token.

#### 3. Casos de uso principales: Inicio de sesión con proveedores externos, acceso delegado a APIs de terceros y arquitecturas modernas de identidad.

 - SSO: single sign on. el usar un único inicio de sesión para todos los servicios de una organización. ejemplo: UMU.
   distinto que LDAP, que solo unifica la autorización a los servicios
 - inicio de sesión con proveedor externo: el iniciar sesión en una aplicación mediante un proveedor de identidad externo como
   google o github.
 - acceso delegado a APIs: cuando el usuario quiere acceder a un servicio desde una aplicación tercera. el usuario inicia sesion en la aplicacion mediante el inicio del servicio, la aplicacion obtiene un token para la API del servicio

#### 4. Roles y actores del sistema: Resource Owner (usuario), Client (aplicación), Authorization Server y Resource Server (y su papel en OAuth vs. OIDC).

 - Resource Owner: tiene la propiedad sobre datos y la potestad de permitir su acceso controlado
 - Client: aplicación a la que el RO quiere entregarle acceso a datos
 - Authorization Server: función que recibe autenticación del usuario y expide tokens al cliente
 - Resource Server: función que contiene los datos del RO, y que requiere tokens para acceder a ellos

#### 5. Arquitectura general y diagramas estructurales: Diagrama de arquitectura del ecosistema, diagrama de casos de uso y otros diagramas de apoyo necesarios para comprender el sistema.

```
+----------------------+
| Authorization Server |<-----------------------------------------+
+----------------------+                                          |
        ^                                                         |
        |                                                         |
        v                                                         v
+----------------+          +--------------------+       +-----------------+
| Resource Owner |<-------->| Application/Client |<----->| Resource Server |
+----------------+          +--------------------+       +-----------------+
```

SSO

```
+-------------+                                                                 
| Auth Server |<--------+--------------+--------------+                         
+-------------+         |              |              |                         
       ^                |              |              |                         
       |          +-----------+  +-----------+  +-----------+                   
       |          | Service 1 |  | Service 2 |  | Service 3 |                   
       |          +-----------+  +-----------+  +-----------+                   
       |                ^              ^              ^                         
       |                +------+-------+--------------+                         
       |                       |                                                
       |                    +----+                                              
       +--------------------| RO |                                              
                            +----+                                              
```

API access

```
                 +-----------------+                                           
                 | Resource Server |<------------------+                       
                 +-----------------+                   |                       
                   ^                                   |        
+-------------+    |                         +--------------------+
| Auth Server |    |                         | Application/Client |             
+-------------+    |                         +--------------------+             
          ^        |                                   ^                        
          |        |                                   |                        
     +----------------+                                |                        
     | Resource Owner |--------------------------------+                        
     +----------------+                                                         
```


### parte 2

#### 6. Conceptos clave y tokens: Scopes, Claims, Access Token, ID Token, Refresh Token, UserInfo endpoint y diferencias entre JWT y tokens opacos.

 - scopes: conjunto de atributos de usuario al que el usuario consiente acceso
 - claims: información que identifica al usuario como email
 - id token: arterfacto que demuestra que el usuario es autenticado. se codifica como un JWT
 - access token: artefacto que permite a la aplicacion acceder a recursos del usuario
 - refresh token: los acccess tokens caducan. existe un mecanismo para con el mismo access token obtener un nuevo acceso refrescado sin interacción de usuario
 - userinfo endpoint: un endpoint que requiere autorización que comparte a la aplicacion atributos del usuario consensuados
 - JWT vs token opaco:
   - JWT es stateless, una estructura compuesta (header.payload.signature) que el servidor de autorización expide datos verificables.
   - token opaco es solo un numero random. el Resource Server tiene que contactar al Authorization Server para comprobarlo, stateful, como un pointer

#### 7. Flujos de funcionamiento y diagramas de secuencia: Authorization Code Flow (y Authorization Code Flow with PKCE), otros flujos relevantes (como Client Credentials) y diagramas de secuencia paso a paso (peticiones, redirecciones e intercambio de tokens).

```
+----------------+  +--------------------+  +----------------------+  +-----------------+
| Resource Owner |  | Application/Client |  | Authorization Server |  | Resource Server |
+----------------+  +--------------------+  +----------------------+  +-----------------+
    | Access req              |                         |                      |       
    +------------------------>|                         |                      |       
    |            Auth req     |                         |                      |       
    |<------------------------+                         |                      |       
    |                         |                         |                      |       
    |        Auth/consent     |                     +-------+                  |       
    +<--------------------------------------------->| Auth  |                  |       
    |        Access code      |                     +-------+                  |       
    +------------------------>|                         |                      |       
    |                         | Token exchange/issue    |                      |       
    |                         +<----------------------->+                      |       
    |                         |                         |                      |       
    |                         | Protected access        |                      |       
    |                         +<---------------------------------------------->+       
    | Anwer                   |                         |                      |       
    |<------------------------+                         |                      |       
    |                         |                         |                      |       
```

### parte 3

#### 8. Seguridad y buenas prácticas del protocolo: Mecanismos como PKCE, State y Nonce, validación de tokens y riesgos comunes (por qué se desaconsejan flujos antiguos como Implicit o Resource Owner Password Credentials).

##### PKCE

El cliente genera un secreto aleatorio llamado code_verifier, y envía un challenge
al inicio del proceso de auth, para que solo el cliente que inició el proceso pueda continuarlo.

```
+----------------+  +--------------------+  +----------------------+  +-----------------+
| Resource Owner |  | Application/Client |  | Authorization Server |  | Resource Server |
+----------------+  +--------------------+  +----------------------+  +-----------------+
    | Access req              |                         |                      |       
    +------------------------>|                         |                      |       
    |            Auth req     | Generate codeverifier   |                      |       
    |<------------------------+                         |                      |       
    |                         |                         |                      |       
    |        Auth/consent     |                     +-------+                  |       
    +<--------------------------------------------->| Auth  |                  |       
    |        Access code      |                     +-------+                  |       
    +------------------------>|                         |                      |       
    |                         | Code verifier/challenge |                      |       
    |                         | Token exchange/issue    |                      |       
    |                         +<----------------------->+                      |       
    |                         |                         |                      |       
    |                         | Protected access        |                      |       
    |                         +<---------------------------------------------->+       
    | Anwer                   |                         |                      |       
    |<------------------------+                         |                      |       
    |                         |                         |                      |       
```

##### State

el parametro `state` se usa para guardar el estado del usuario antes del proceso de autorización, para
que cuando este termine, el usuario sea devuelto a la pagina que provocó el proceso de autorización.

##### Nonce

Numero aleatorio añadido a los tokens antes de firmar/encriptar para mitigar el ataque de repetición

##### Validacion de tokens

Hay dos tipos según el tipo de token.

 - Introspección: token general/opaco. imposible verificarlo sin comunicación con el autorization server, que tiene un endpoint
 que mediante el token devuelve la información del token
 - Validación por firma: tokens JWT, el token es validado por su firma y el token contiene toda la información
 necesaria. como no requiere comunicación con el AS, no es posible saber si ha sido revocado

##### Desaconsejado

 - Implicit: antes de que CORS existiera, las apps de navegador necesitaban una manera de
 obtener los tokens - directamente en la URL. esto está deprecado porque la URL es muy expuesta
 - ROPC: obtiene un token directamente por un usuario/contraseña. porque requiere que los usuarios
 le den su usuario/contraseña a la aplicación.

## trabajo

La idea es que nos los repartamos para exponerlos. Sin embargo, lo ideal es que cada uno haga la investigación completa de todos los puntos, mas que nada para tener idea de lo que hablan los demás. Además de que hay que montar un mini programa de demostración que utilice la tecnología.

Propongo dos formas de realizar la presentación: 
1. Dos personas se encargan de hacer la ponencia a viva voz y el tercero se encarga de montar el escenario.
2. Los tres exponemos y los tres participamos en la implementación del escenario.

En lo personal prefiero la 1 ya que la 2 requiere mas esfuerzo de coordinación, a mi parecer.
Díganme si están de acuerdo con esta estructura y cual de las 2 modalidades que dije les parece mejor. También pueden proponer otra estructura.

