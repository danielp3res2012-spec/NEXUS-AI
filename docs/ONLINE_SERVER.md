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
