# Extractor Xbox

App para Android que saca los archivos de una imagen de disco de **Xbox original** (`.iso` / `.xiso`, completa de Redump o recortada) a una carpeta del celular. No necesita computadora.

Sirve, por ejemplo, para **Halo 2 (native port)**, que pide una carpeta con `default.xbe`, `maps` y `bink` en vez del `.iso`.

## Cómo se usa

1. Descarga el APK de la [última versión](../../releases/latest) e instálalo.
2. **Elegir la imagen del disco**: tu `.iso`.
3. **Elegir dónde guardar**: por ejemplo, una carpeta nueva en Descargas.
4. **Extraer**. Deja la app abierta; la pantalla se queda encendida.

Crea dentro una carpeta con el nombre de la imagen. Si se corta, dale a Extraer otra vez: los archivos que ya estaban completos se saltan.
La carpeta `$SystemUpdate` (actualización del sistema de la Xbox) no se copia.

No trae ningún juego ni archivo de Xbox: tú pones la imagen de tu propio disco.

## Compilación

GitHub Actions compila y publica cada cambio en `main` ([build.yml](.github/workflows/build.yml)).
El lector del formato está en [XisoReader.java](app/src/main/java/io/github/freedsny/xisoextractor/XisoReader.java) y no depende de Android.
