# Modelo generativo local de NEXUS

La aplicación integra el runtime LiteRT-LM de Google para ejecutar un modelo de texto en el teléfono, sin enviar ese mensaje a un servidor.

## Modelo elegido

- Repositorio: `litert-community/Qwen3-0.6B`
- Archivo: `Qwen3-0.6B.litertlm`
- Tamaño publicado: aproximadamente 614 MB.
- Licencia indicada por la tarjeta del modelo: Apache 2.0.
- SHA-256 esperado: `c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108`
- Runtime Android: `com.google.ai.edge.litertlm:litertlm-android:0.18.0`
- Backend inicial: CPU, para evitar depender de OpenCL/GPU en dispositivos de gama de entrada.

Fuentes oficiales:
- Modelo y descarga: https://huggingface.co/litert-community/Qwen3-0.6B
- Guía Android LiteRT-LM: https://developers.google.com/edge/litert-lm/android

## Cómo instalarlo en NEXUS

1. Abre NEXUS y pulsa **Descargar modelo local (614 MB)**. La descarga es opcional y solo comienza cuando pulsas el botón.
2. Android muestra el progreso en sus notificaciones. La descarga requiere Internet y puede consumir muchos datos.
3. Cuando termine, NEXUS comprueba el tamaño y la huella SHA-256.
4. Pulsa **Cargar modelo local**. La primera carga puede tardar.
5. Selecciona **Solo local** o **Automático** en el selector de IA.

La aplicación requiere al menos 1,2 GB de espacio libre antes de iniciar la descarga. Conviene cerrar otras aplicaciones antes de cargar el modelo. La memoria RAM y el rendimiento dependen del modelo exacto de Samsung A16, la RAM disponible y la temperatura. No se garantiza que el modelo cargue en todas las variantes del A16; si Android termina la aplicación por falta de memoria, utiliza la base local pequeña.

El archivo se guarda en el directorio privado externo de la aplicación, no dentro de la APK. Se puede borrar desde los ajustes de almacenamiento de Android al desinstalar la app.

## Alcance y privacidad

- Una vez descargado, el modelo local puede generar respuestas sin conexión.
- El modo local generativo no utiliza el servidor online.
- La base local de preguntas y respuestas sigue disponible como respaldo si el modelo no se ha descargado o no puede cargarse.
- El modelo es pequeño y puede equivocarse; verifica información importante.
- La integración inicial usa CPU y una conversación persistente durante la vida del proceso. No realiza captura de pantalla ni controla los botones internos de otras aplicaciones.
- No se ha validado todavía el rendimiento real en un Samsung A16. La compilación CI solo comprueba que el proyecto compila.

## Servicio online

El modo online sigue siendo independiente. Debes desplegar el servicio con `render.yaml`, configurar secretos privados del hosting y pegar en NEXUS la URL HTTPS terminada en `/v1/answer` y el token de cliente. No publiques claves privadas en el repositorio.
