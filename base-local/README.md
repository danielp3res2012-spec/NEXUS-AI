# Base local de NEXUS AI

Esta carpeta contiene la base de conocimientos inicial dividida en cuatro fragmentos de texto.

## Orden obligatorio
1. parte-01.txt
2. parte-02.txt
3. parte-03.txt
4. parte-04.txt

Los fragmentos son consecutivos: no agregues títulos ni líneas entre ellos. Al concatenarlos en ese orden se reconstruye el archivo JSON completo.

Archivo de destino dentro de Android:
app/src/main/assets/nexus_base_local.json

Esta base contiene 32 pares de pregunta/respuesta. Es una base de conocimiento estática; por sí sola no es un modelo generativo ni queda conectada a la app hasta que el código la cargue y consulte.
