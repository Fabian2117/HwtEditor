# HwtEditor

Editor de temas Huawei (.hwt) para Android (EMUI 14+), compilable en la nube con GitHub Actions.

## Funciones
- Abrir/sobrescribir `.hwt` directo en `Huawei/Themes` (SAF + backup automático)
- Reemplazar imágenes con redimensionado automático
- Cambiar color de sistema, reloj y fecha (selector HSV libre)
- Editar `description.xml`
- AOD circular a partir del fondo o imagen elegida
- **Nuevo: Packs de iconos (.zip)**

## Formato del pack de iconos (.zip)
En la raíz del ZIP:
- `manifest.json`
- `mapping.json`
- `icons/` (PNGs, 512x512 recomendado RGBA)

### Ejemplo `manifest.json`
```json
{
  "name": "Mi Pack",
  "author": "Fabian",
  "version": "1.0",
  "emui": "14.0",
  "size": 512,
  "style": "rounded"
}
