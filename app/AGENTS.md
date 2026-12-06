# Precisão dos valores das moedas

- Sempre respeitar, na exibição, as casas decimais usadas nas transferências de cada moeda/token na respectiva rede e contrato.
- Usar `CoinCatalog` e `Stablecoins` como fonte única de precisão. O símbolo sozinho não determina as casas decimais.
- Não arredondar nem truncar quantidades de moedas para duas casas por serem stablecoins, nem aplicar um limite visual genérico. Separadores de decimal e milhar podem seguir o idioma, preservando o valor exato.
- Não converter quantidades de moedas para `Float` ou `Double`. Arredondamento monetário de preços/estimativas em moeda fiduciária deve permanecer separado das quantidades das moedas.
