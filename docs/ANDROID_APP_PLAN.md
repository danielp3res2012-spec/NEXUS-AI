# Plan de aplicación Android de NEXUS AI

## Situación

El repositorio contiene un modelo experimental PyTorch y herramientas de entrenamiento/evaluación. No contiene todavía una app Android ni un APK. No se debe anunciar compatibilidad móvil hasta construir y probar un paquete real.

## Arquitectura recomendada

Para el primer prototipo Android:

1. Mantener el entrenamiento en Google Colab o una computadora con GPU.
2. Exportar el modelo entrenado a un formato de inferencia móvil compatible y verificar equivalencia numérica con PyTorch.
3. Crear una app Android nativa con Kotlin y una interfaz sencilla: historial local, cuadro de texto, botón de enviar, detener generación y borrar conversación.
4. Ejecutar el modelo localmente solo si el tamaño, RAM, velocidad y consumo térmico son aceptables. Si no, usar un servicio remoto bajo control del propietario, con aviso claro y sin enviar conversaciones sin consentimiento.
5. Añadir almacenamiento local cifrado solo si realmente se necesita guardar conversaciones; ofrecer borrado completo.
6. Compilar APK debug para pruebas y AAB/APK release firmado para distribución. Guardar la clave de firma fuera de GitHub.
7. Probar en varios niveles de Android, arquitecturas CPU y tamaños de RAM. El Samsung A16 es un dispositivo objetivo, no una garantía de compatibilidad.

## Puerta técnica antes de Android

No empezar la integración definitiva hasta tener:
- checkpoint entrenado y reproducible;
- conjunto de evaluación independiente;
- calidad mínima medida en tareas concretas;
- formato de exportación compatible con Android;
- benchmark de RAM, latencia y tamaño del modelo.

## Lo que falta para compilar

- Decidir si la inferencia será local o remota.
- Seleccionar y validar runtime Android (por ejemplo, ExecuTorch u ONNX Runtime Mobile).
- Adaptar/exportar el Transformer y validar el tokenizador.
- Proyecto Gradle/Kotlin, interfaz, permisos mínimos y gestión de errores.
- Firma, pruebas de instalación, pruebas en dispositivos y publicación.

## Por qué no hay APK todavía

El modelo actual no tiene pesos entrenados útiles. Una app con una pantalla de chat pero sin un motor funcional sería una maqueta engañosa. La APK se debe generar después de validar el modelo exportado y el runtime móvil.
