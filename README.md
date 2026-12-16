# NEXUS AI

NEXUS AI es un proyecto educativo para construir un modelo de lenguaje pequeño **desde pesos aleatorios**, sin descargar pesos de ChatGPT ni de otro modelo preentrenado.

## Estado actual

**Prototipo experimental.** Incluye un Transformer decoder pequeño, entrenamiento desde texto, generación carácter por carácter y chat de terminal. No es todavía un asistente comparable con ChatGPT ni sigue instrucciones de forma fiable.

## Requisitos

- Python 3.10 o posterior.
- PyTorch 2.2 o posterior.
- Un corpus UTF-8 propio y con permiso de uso.
- Para experimentos mayores, una GPU en la nube (por ejemplo, Google Colab).

Android puede utilizarse para editar el proyecto. El entrenamiento de este modelo es más práctico en una computadora o GPU en la nube; instalar PyTorch en Termux no funciona de manera uniforme.

## Preparación

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

En Windows: `.venv\\Scripts\\activate`.

## Preparar los datos

Crea `data/entrenamiento.txt` con texto UTF-8 que tengas derecho a utilizar. El archivo de ejemplo solo muestra el formato: no sirve para entrenar un modelo útil. No incluyas contraseñas, datos privados ni conversaciones de otras personas sin permiso.

## Entrenar

```bash
python -m nexus_ai.train --data data/entrenamiento.txt --steps 2000 --seed 42
```

Opciones principales:
- `--steps`: pasos de entrenamiento.
- `--batch-size`: ejemplos por lote.
- `--block-size`: longitud del contexto.
- `--eval-interval`: frecuencia de evaluación.
- `--seed`: semilla para repetir experimentos.
- `--device auto|cpu|cuda`: selección del dispositivo.
- `--out`: ruta del checkpoint.

El modelo se guarda en `checkpoints/nexus.pt`.

## Conversar

```bash
python -m nexus_ai.chat --checkpoint checkpoints/nexus.pt
```

También puedes ajustar `--max-new-tokens`, `--temperature` y `--top-k`. Escribe `salir` para terminar.

## Ejecutar pruebas

```bash
python -m unittest discover -s tests -v
```

GitHub Actions ejecuta estas pruebas automáticamente al subir cambios o abrir un pull request.

## Estructura

- `nexus_ai/model.py`: arquitectura Transformer decoder causal.
- `nexus_ai/train.py`: vocabulario, lotes, entrenamiento y checkpoint.
- `nexus_ai/chat.py`: generación interactiva en terminal.
- `tests/`: pruebas automáticas básicas.
- `.github/workflows/tests.yml`: comprobación automática.

## Lo que todavía falta

1. Corpus grande, legal, variado y revisado.
2. Tokenizador subword (BPE o SentencePiece), en lugar de caracteres.
3. Evaluación reproducible con métricas y un conjunto de validación separado.
4. Mejoras de arquitectura, entrenamiento y ajuste supervisado.
5. Memoria conversacional controlada y manejo de contexto.
6. Evaluaciones de seguridad, privacidad y resistencia a instrucciones maliciosas.
7. Interfaz Android y motor de inferencia móvil optimizado.
8. Pruebas reales en el Samsung A16 y mediciones de RAM, velocidad y batería.
9. Distribución instalable (APK/AAB), firma y actualizaciones.

## Uso responsable

El modelo puede inventar información o reproducir sesgos. No debe utilizarse como autoridad médica, legal o financiera. Revisa los datos y sus licencias antes de entrenar.
