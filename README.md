# NEXUS AI

NEXUS AI es un proyecto educativo para construir un modelo de lenguaje pequeño **desde pesos aleatorios**, sin descargar pesos de ChatGPT ni de otro modelo preentrenado.

## Estado actual

**Prototipo experimental, todavía sin entrenamiento de calidad.** Incluye un Transformer decoder pequeño, tokenización UTF-8 por bytes, entrenamiento desde texto, evaluación y chat de terminal. No es todavía un asistente comparable con ChatGPT ni sigue instrucciones de forma fiable.

El tokenizador actual reconoce cualquier texto UTF-8 mediante un vocabulario fijo de 256 bytes. Es un paso robusto para varios idiomas, pero no es tan eficiente como BPE o SentencePiece; estos son hitos posteriores. Al generar bytes al azar pueden aparecer secuencias UTF-8 no válidas.

## Requisitos

- Python 3.10 o posterior.
- PyTorch 2.2 o posterior.
- Un corpus UTF-8 propio y con permiso de uso.
- Para experimentos mayores, una GPU en la nube (por ejemplo, Google Colab).

Android puede utilizarse para editar el proyecto y abrir el cuaderno de Colab. El entrenamiento de este modelo es más práctico en una computadora o GPU en la nube; instalar PyTorch en Termux no funciona de manera uniforme.

## Preparación

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

En Windows: `.venv\\Scripts\\activate`.

## Preparar los datos

Crea `data/entrenamiento.txt` con texto UTF-8 que tengas derecho a utilizar. El archivo de ejemplo solo muestra el formato: no sirve para entrenar un modelo útil. No incluyas contraseñas, datos privados ni conversaciones de otras personas sin permiso.

Separa también un archivo de evaluación, por ejemplo `data/evaluacion.txt`, que no se use durante el entrenamiento. Evita que contenga fragmentos copiados del corpus de entrenamiento.

## Entrenar

```bash
python -m nexus_ai.train --data data/entrenamiento.txt --steps 2000 --seed 42 --save-interval 250
```

Opciones principales: `--steps`, `--batch-size`, `--block-size`, `--eval-interval`, `--save-interval`, `--seed`, `--device auto|cpu|cuda` y `--out`.

El entrenamiento divide el archivo en un segmento de entrenamiento y otro de validación. Si el corpus es demasiado pequeño, la validación interna reutiliza el segmento de entrenamiento y avisa; esa métrica no sustituye una evaluación independiente.

### Reanudar un entrenamiento

Los checkpoints guardan el modelo, el optimizador y el estado aleatorio. Para continuar, conserva exactamente el mismo corpus y usa la misma ruta de checkpoint:

```bash
python -m nexus_ai.train --data data/entrenamiento.txt --steps 4000 --seed 42 --save-interval 250 --resume
```

En este ejemplo, si el checkpoint ya contiene 2000 pasos, el entrenamiento continúa hasta 4000. El programa rechaza reanudar si el corpus o la configuración del modelo cambian. Conserva el checkpoint fuera del almacenamiento temporal de Colab, por ejemplo en Google Drive.

## Evaluar con datos separados

```bash
python -m nexus_ai.evaluate --checkpoint checkpoints/nexus.pt --data data/evaluacion.txt
```

El programa muestra pérdida y perplejidad medidas en bytes. Son métricas de predicción del siguiente byte, no una medida directa de si el asistente responde bien.

## Conversar

```bash
python -m nexus_ai.chat --checkpoint checkpoints/nexus.pt
```

Puedes ajustar `--max-new-tokens`, `--temperature` y `--top-k`. Escribe `salir` para terminar. Los checkpoints de la primera versión, basados en caracteres, siguen siendo compatibles con el chat.

## Ejecutar pruebas

```bash
python -m unittest discover -s tests -v
```

GitHub Actions está configurado para ejecutar estas pruebas al subir cambios o abrir un pull request. Comprueba la pestaña Actions del repositorio para ver el resultado de cada ejecución.

## Estructura

- `nexus_ai/model.py`: arquitectura Transformer decoder causal.
- `nexus_ai/tokenizer.py`: tokenizador UTF-8 por bytes.
- `nexus_ai/train.py`: entrenamiento y checkpoints reanudables.
- `nexus_ai/evaluate.py`: evaluación independiente.
- `nexus_ai/chat.py`: generación interactiva en terminal.
- `tests/`: pruebas automáticas.
- `.github/workflows/tests.yml`: integración continua.
- `NEXUS_AI_Colab.ipynb`: cuaderno para entrenar desde Android mediante Colab.


## Limpiar y deduplicar un corpus

Primero conserva el archivo original y crea una copia limpia:

```bash
python -m nexus_ai.prepare_data --input data/entrenamiento_original.txt --output data/entrenamiento.txt
```

La herramienta normaliza Unicode, espacios y saltos de línea, elimina párrafos repetidos y filtra líneas demasiado cortas. No verifica licencias ni detecta todos los datos personales; revisa manualmente el contenido y la procedencia antes de entrenar.

## Aplicación Android (prototipo 0.1.0)

Se añadió una app Android nativa con una interfaz WebView local y una base de conocimientos integrada desde `data/entrenamiento.txt`. Puede responder sin Internet mediante coincidencia de palabras con las preguntas guardadas; si no encuentra una coincidencia suficiente, lo indica en lugar de inventar una respuesta. **No ejecuta todavía el Transformer PyTorch ni es un modelo generativo.**

El workflow [Build NEXUS AI Android APK](.github/workflows/android-apk.yml) compila un APK de depuración en GitHub Actions. Para obtenerlo: abre la pestaña **Actions**, selecciona el workflow, espera a que termine correctamente y descarga el artefacto `NEXUS-AI-Android-debug`. El archivo APK está dentro del ZIP del artefacto. Es una compilación de prueba, no una versión firmada para publicar.

La integración del modelo neuronal queda pendiente: entrenar y evaluar un checkpoint, exportarlo a un runtime móvil y probar memoria, velocidad y compatibilidad en dispositivos reales. Consulta [docs/ANDROID_APP_PLAN.md](docs/ANDROID_APP_PLAN.md).

## Lo que todavía falta

1. Corpus amplio, legal, variado y revisado.
2. Tokenizador subword (BPE o SentencePiece).
3. Evaluación conversacional humana y conjuntos de pruebas dedicados.
4. Mejoras de arquitectura, entrenamiento y ajuste supervisado.
5. Memoria conversacional controlada y manejo de contexto.
6. Evaluaciones de seguridad, privacidad y resistencia a instrucciones maliciosas.
7. Interfaz Android y motor de inferencia móvil optimizado.
8. Pruebas reales en teléfonos de distintas capacidades.
9. Distribución instalable (APK/AAB), firma y actualizaciones.

## Uso responsable

El modelo puede inventar información o reproducir sesgos. No debe utilizarse como autoridad médica, legal o financiera. Revisa los datos y sus licencias antes de entrenar.


## Auditar el archivo antes de entrenar

Puedes comprobar el tamaño, la cantidad de párrafos repetidos y la codificación sin imprimir el contenido privado:

```bash
python -m nexus_ai.inspect_data --data data/entrenamiento.txt --block-size 128
```

El informe no garantiza que el corpus sea correcto ni que tenga calidad suficiente. Úsalo como revisión inicial; verifica manualmente las fuentes, los permisos y la separación entre entrenamiento y evaluación.


## Ajuste supervisado con instrucciones y respuestas

Después de entrenar un checkpoint base, puedes enseñarle el formato de conversación con un archivo JSONL. Cada línea debe ser un objeto con dos campos: `instruction` y `response`. Consulta el formato en [data/instrucciones.jsonl.example](data/instrucciones.jsonl.example); son solo ejemplos de formato, no un conjunto de datos suficiente para entrenar.

Guarda tus datos reales en `data/instrucciones.jsonl` (ese archivo no debe subirse al repositorio público). Usa muchos ejemplos variados, correctos y autorizados, y separa los ejemplos de validación del entrenamiento en un conjunto futuro más amplio. El script reserva automáticamente el último 10 % de las filas para validación.

Primero entrena el modelo base con un contexto suficientemente amplio, por ejemplo `--block-size 512`. El ajuste supervisado no puede cambiar el tamaño de contexto del checkpoint inicial. Cada ejemplo debe caber dentro de ese límite en bytes UTF-8.

Con un checkpoint base ya entrenado:

```bash
python -m nexus_ai.finetune --data data/instrucciones.jsonl --init-from checkpoints/nexus.pt --out checkpoints/nexus-instruct.pt --steps 1000 --batch-size 8
```

El ajuste supervisado calcula la pérdida sobre la respuesta, no sobre el texto de la instrucción. El checkpoint resultante se puede abrir con `nexus_ai.chat` usando `--checkpoint checkpoints/nexus-instruct.pt`. Esto no garantiza respuestas correctas: la calidad depende del tamaño, variedad, precisión y evaluación de los datos.
