# Servidor online de NEXUS AI

Este servicio implementa el contrato que consume la aplicación Android en `POST /v1/answer`. Es compatible con proveedores que implementan el formato OpenAI Chat Completions.

## Variables secretas del hosting
- `NEXUS_CLIENT_TOKEN`: token privado que se introduce en la configuración de NEXUS en el teléfono.
- `NEXUS_PROVIDER_API_KEY`: clave del proveedor de IA. Debe permanecer únicamente en los secretos del servidor.
- `NEXUS_PROVIDER_BASE_URL`: URL base HTTPS del proveedor, terminada normalmente en `/v1`.
- `NEXUS_MODEL`: identificador del modelo disponible en el proveedor.

No subas valores reales a GitHub, no los pongas en el HTML ni los compartas en el chat.

## Despliegue
1. Despliega la carpeta raíz del repositorio como servicio Docker usando el archivo `Dockerfile`.
2. Añade las cuatro variables anteriores como secretos/variables privadas en el proveedor de hosting.
3. Publica el servicio con HTTPS.
4. Comprueba `https://TU-DOMINIO/health`. El campo `provider_configured` debe ser `true`.
5. En NEXUS selecciona modo online o automático, pega `https://TU-DOMINIO/v1/answer` y el mismo `NEXUS_CLIENT_TOKEN`, y guarda.

## Límites y seguridad
- El servidor limita el texto entrante a 4.000 caracteres y aplica un límite básico de 20 solicitudes por minuto por IP (en memoria, por instancia).
- Para producción con varios servidores se necesita rate limiting compartido y monitorización.
- El token del cliente protege el endpoint frente a llamadas casuales, pero no sustituye controles de cuota del proveedor.
- Las conversaciones se envían al proveedor configurado cuando se usa el modo online. Informa a los usuarios y revisa la política de privacidad del proveedor.
- Usa un proveedor y modelo al que tengas acceso y cuya API admita Chat Completions.

## Despliegue guiado con Render

El archivo `render.yaml` prepara el servicio Docker y solicita configurar los secretos de forma privada. Para publicarlo:
1. Un adulto responsable debe crear o administrar la cuenta de hosting y revisar posibles costes, límites y condiciones de edad del proveedor.
2. En Render, crea un servicio nuevo desde el repositorio GitHub y usa el Blueprint `render.yaml`.
3. Introduce los valores secretos `NEXUS_CLIENT_TOKEN`, `NEXUS_PROVIDER_API_KEY` y `NEXUS_MODEL` en el panel privado del servicio. No los publiques en GitHub ni en el chat.
4. Espera a que el despliegue termine y copia la URL HTTPS asignada.
5. Abre `/health` en esa URL. Para habilitar respuestas, `provider_configured` debe indicar `true`.
6. En NEXUS, pega la URL terminada en `/v1/answer` y el token de cliente en la configuración.

El plan gratuito y sus límites pueden cambiar, puede suspender servicios inactivos y no garantiza disponibilidad permanente. El uso del proveedor de IA puede generar costes separados; establece límites de gasto antes de habilitarlo.
