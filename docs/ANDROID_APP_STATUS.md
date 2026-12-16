# Estado técnico de NEXUS AI para Android

## Funciones presentes en el prototipo
- Interfaz Android con WebView y base local de preguntas y respuestas.
- Historial local de hasta 100 mensajes.
- Entrada de voz mediante el reconocedor de Android y lectura de respuestas con TextToSpeech.
- Apertura de aplicaciones instaladas mediante el lanzador de Android.
- Integración básica de estado y solicitud de permiso de Shizuku.
- Servicio foreground solicitado expresamente por el usuario, con notificación persistente.
- Selector de modo local, online y automático. El selector y el contrato HTTP del cliente existen, pero no implican que ya haya un modelo remoto conectado.
- Consulta manual de actualizaciones publicadas en GitHub Releases. Android exige confirmación del usuario para instalar la actualización; no es una instalación silenciosa.

## Límites actuales
- El modo local es recuperación aproximada sobre el archivo de entrenamiento, no inferencia de un LLM.
- El Transformer PyTorch del repositorio es experimental. No hay evidencia de un checkpoint validado, tokenizador empaquetado ni runtime de inferencia Android integrado en la APK.
- El modo online requiere desplegar un servidor HTTPS compatible con el contrato del cliente. La clave del proveedor debe existir únicamente como secreto del servidor, nunca en HTML, Kotlin, APK o repositorio.
- Shizuku no implementa por sí solo captura de pantalla ni control universal de interfaces. La captura requiere MediaProjection y consentimiento visible; el control de elementos requiere un servicio de accesibilidad activado manualmente.
- El servicio foreground no puede garantizar que Android o el fabricante no terminen el proceso, y no sobrevive a un force-stop del usuario.
- La apertura de aplicaciones está implementada; jugar de forma autónoma o controlar juegos no está implementado.

## Contrato del servicio online esperado por la APK
La URL configurada en la aplicación debe ser HTTPS y aceptar:
- Método: POST
- Cabecera: Content-Type: application/json
- Cuerpo: {"message":"texto del usuario","language":"es"}
- Cabecera adicional: Authorization: Bearer TOKEN_DEL_CLIENTE
- Respuesta: {"response":"texto generado"}

El servidor debe autenticar y limitar las solicitudes para impedir abuso. Debe proteger la clave del proveedor en variables de entorno o secretos del hosting. No se debe distribuir una clave privada dentro de la APK.

## Próximos hitos técnicos
1. Mantener el contrato de la interfaz Android y probar el puente Kotlin/JavaScript en CI.
2. Implementar y desplegar el backend seguro, configurar límites de uso, autenticación y política de privacidad.
3. Elegir un modelo local pequeño con licencia compatible, descargar sus pesos desde una fuente oficial, cuantizarlo y medir RAM, almacenamiento, latencia y temperatura en el Samsung A16.
4. Integrar un runtime Android compatible y validar la inferencia con pruebas reales; no sustituir el modelo por respuestas fijas ni declarar el modo local como LLM antes de esto.
5. Añadir captura de pantalla solo mediante MediaProjection y permiso visible del usuario, y accesibilidad solo con activación manual.
6. Probar instalación, actualización firmada, segundo plano y recuperación en varios dispositivos Android.

## Verificación
La compilación de CI comprueba que el código se construye, no que todas las funciones funcionen en un teléfono. Cada hito requiere pruebas en un dispositivo real y registro de errores.
