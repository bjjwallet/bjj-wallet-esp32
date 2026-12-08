# Fonte da interface

`airlock_chinese_16.c` é um subconjunto de **WenQuanYi Zen Hei**, a fonte
`../../../ui/font/font.ttc` da carteira original. Inclui os caracteres dos oito
idiomas: português, inglês, espanhol, francês, mandarim, japonês, italiano e alemão.
Também fornece os acentos usados como fallback das fontes Montserrat.

O gerador lê todos os catálogos de `ui/locales/` e falha se a fonte de origem não
contiver algum caractere necessário. Os builds usam o arquivo C já gerado.

Licença: **GPL v2 com exceção para incorporação de fontes**, conforme
`../../../ui/font/LICENSE`. O símbolo C histórico foi preservado.

Gerado com `../../tools/generate_ui_font.py`, fonttools e lv_font_conv 1.5.3.

Os glifos `銀`, `银` e `黄` foram acrescentados pelo CoreText do macOS, a partir
da mesma TTC incluída no projeto. Para acrescentar caracteres ausentes sem
instalar ferramentas, execute `python3 hardware/esp32/tools/extend_ui_font.py`
na raiz do repositório. O script mantém os bitmaps existentes e atualiza o cmap
esparso; os builds continuam usando somente o C já gerado.
