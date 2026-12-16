# NEXUS AI

NEXUS AI es un proyecto educativo para construir un modelo de lenguaje pequeño **desde cero**, sin descargar pesos de ChatGPT ni de otro modelo preentrenado.

## Estado

**Versión inicial: prototipo de investigación.** Incluye un Transformer decoder pequeño, entrenamiento desde texto y generación de texto. No es todavía un asistente comparable con ChatGPT: su calidad depende de los datos, el tamaño del modelo y el entrenamiento.

## Qué necesitas

- Python 3.10 o posterior.
- PyTorch.
- Un archivo de texto propio y con permiso de uso para entrenar.
- Para entrenamientos mayores, una GPU en la nube (por ejemplo, Google Colab).

Android puede utilizarse para editar el proyecto y ejecutar tareas ligeras. El entrenamiento de modelos grandes no es realista en un teléfono; PyTorch tampoco está disponible de forma uniforme en todas las instalaciones de Termux.

## Preparación

```bash
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

En Windows activa el entorno con `.venv\\Scripts\\activate`.

## Entrenar

Coloca texto UTF-8 que tengas derecho a utilizar en `data/entrenamiento.txt`. El corpus debe ser suficientemente grande y de buena calidad. Después:

```bash
python -m nexus_ai.train --data data/entrenamiento.txt --steps 2000
```

El modelo y su vocabulario se guardan en `checkpoints/nexus.pt`.

## Conversar

```bash
python -m nexus_ai.chat --checkpoint checkpoints/nexus.pt
```

Escribe `salir` para terminar. El modelo genera texto carácter por carácter; en esta primera versión no sigue instrucciones de forma fiable.

## Estructura

- `nexus_ai/model.py`: arquitectura Transformer decoder.
- `nexus_ai/train.py`: preparación de vocabulario y entrenamiento.
- `nexus_ai/chat.py`: generación interactiva.
- `data/entrenamiento.txt.example`: ejemplo mínimo de formato, no un corpus útil para entrenar.

## Próximos hitos

1. Mejorar tokenización y evaluación.
2. Preparar un corpus amplio, legal y curado.
3. Entrenar en GPU y registrar experimentos.
4. Añadir ajuste supervisado, pruebas de seguridad y evaluación.
5. Crear una interfaz Android y optimizar inferencia móvil.

## Uso responsable

No introduzcas datos personales, secretos ni material sin derechos. El modelo puede producir información falsa o sesgada; no debe utilizarse como autoridad médica, legal o financiera.
