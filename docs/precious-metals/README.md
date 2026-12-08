# Ouro e prata EVM — implementação de 08/12/2026

Foram habilitados somente os 17 contratos EVM da validação prévia: PAXG, XAUT, XAUt0, KAU, XAUM, KAG, XAGM e SilverNZ. Os tokens pendentes, variantes não EVM e SLVon (ETF) permanecem fora desta entrega. O catálogo passa a ter 23 redes, 23 moedas nativas e 81 tokens, totalizando 104 ativos.

## Contratos e precisão

A evidência de emissor e as leituras de chain ID, bytecode, símbolo e `decimals()` estão em [validated-evm-2026-12-08.json](validated-evm-2026-12-08.json). As quantidades usam aritmética inteira/decimal exata; as taxas continuam na moeda nativa da rede.

| Rede | Token | Metal | Contrato | Decimais |
| --- | --- | --- | --- | --- |
| ethereum | PAXG | ouro | `0x45804880de22913dafe09f4980848ece6ecbaf78` | 18 |
| base | PAXG | ouro | `0xe904AEA5E1b110c9174728fA2efFc8aeD19E98Ef` | 18 |
| ethereum | XAUT | ouro | `0x68749665FF8D2d112Fa859AA293F07A622782F38` | 6 |
| bsc | XAUT | ouro | `0x21cAef8A43163Eea865baeE23b9C2E327696A3bf` | 6 |
| arbitrum | XAUt0 | ouro | `0x40461291347e1eCbb09499F3371D3f17f10d7159` | 6 |
| polygon | XAUt0 | ouro | `0xF1815bd50389c46847f0Bda824eC8da914045D14` | 6 |
| avalanche | XAUt0 | ouro | `0x2775d5105276781B4b85bA6eA6a6653bEeD1dd32` | 6 |
| hyperevm | XAUt0 | ouro | `0xf4D9235269a96aaDaFc9aDAe454a0618eBE37949` | 6 |
| ethereum | KAU | ouro | `0x14DAB79fD7B7B3f748d434812Fd6a9Aac460EA52` | 18 |
| ethereum | KAG | prata | `0x56Ba8B58B7d1f6d384A1C4dD553F39ebc8741B8e` | 18 |
| ethereum | XAUM | ouro | `0x2103E845C5E135493Bb6c2A4f0B8651956eA8682` | 18 |
| bsc | XAUM | ouro | `0x23AE4fd8E7844cdBc97775496eBd0E8248656028` | 18 |
| hyperevm | XAUM | ouro | `0x14F0DFC32e8af769961B31ba3e89389bD6797652` | 9 |
| ethereum | XAGM | prata | `0x123ffe0a3C62878dcbee2742227dc8990058d9E1` | 9 |
| ethereum | SilverNZ | prata | `0x0D4065979a081Be0C5832E307ca17675080687aA` | 18 |
| polygon | SilverNZ | prata | `0x0D4065979a081Be0C5832E307ca17675080687aA` | 18 |
| base | SilverNZ | prata | `0x0D4065979a081Be0C5832E307ca17675080687aA` | 18 |

## App e cold wallet

O app registra automaticamente os tokens validados para as contas sincronizadas, preservando endereços, caminhos, IDs e saldos existentes. O firmware projeta o mesmo catálogo em recebimento e assinatura; símbolo, chain ID, contrato e casas decimais permanecem fixados no assinador. Não são aceitos contratos arbitrários enviados pelo celular.

Os rótulos exibem o metal entre parênteses nas listas, detalhes, recebimento, envio, histórico e confirmação física: `(Gold)/(Silver)` em inglês, `(Ouro)/(Prata)` em português, com traduções para espanhol, francês, alemão, italiano, japonês e chinês. Os símbolos canônicos usados por contratos, RPCs e ícones não são traduzidos. Foram acrescentados à fonte embarcada os glifos CJK ausentes.

O firmware anuncia `precious_metals_signing_version=1`; o app recusa o envio desses tokens para firmwares antigos, mesmo que anunciem a assinatura EVM genérica. Atualize o firmware antes dos testes físicos de envio.

As cotações usam IDs de mercado explícitos para os sete tokens que têm fonte verificada. SilverNZ não possui feed verificado: o saldo em tokens continua disponível e o valor em dólar fica desconhecido. Falhas ou preços inválidos não viram zero. Um saldo não nulo sem cotação também mantém o total da rede desconhecido.

## Ícones

Os oito logotipos estão incluídos no app (PNG 128 × 128) e no firmware (32 × 32, RGB565 com alfa). Fontes e hashes constam também do manifesto do catálogo de ícones. O catálogo embarcado com todos os ícones usa 42.691 bytes de PNGs e índice, abaixo do orçamento de 49.152 bytes.

| Token | Origem do ícone |
| --- | --- |
| PAXG | [Logotipo](https://coin-images.coingecko.com/coins/images/9519/large/asset-paxg.png?1785284785) |
| XAUT | [Logotipo](https://coin-images.coingecko.com/coins/images/10481/large/logo.png?1774627372) |
| XAUt0 | [Logotipo](https://coin-images.coingecko.com/coins/images/66560/large/XAUt0_Token_Icon_Gold.png?1749747942) |
| KAU | [Logotipo](https://assets.coingecko.com/coins/images/29788/standard/kau-currency-ticker.png?1696528718) |
| KAG | [Logotipo](https://coin-images.coingecko.com/coins/images/29789/large/kag-currency-ticker.png?1696528719) |
| XAUM | [Logotipo](https://coin-images.coingecko.com/coins/images/51962/large/xaum_200px_logo_1x.png?1733560735) |
| XAGM | [Logotipo](https://assets.coingecko.com/coins/images/102172552/standard/XAGM_icon.png?1773848751) |
| SilverNZ | [Logotipo](https://www.techemynt.com/wp-content/uploads/2025/12/silvernz.svg) |

## Validação

- Testes de cada novo contrato, menor unidade, rejeição de contrato/rede/decimais alterados e proteção contra firmware antigo.
- Todos os tokens EVM exercitados em leitura de saldo, estimativa e envio de bytes verificados ao RPC da própria rede.
- Vetores do assinador C++ do firmware regenerados a partir de mnemonic pública de teste e verificados pelo decodificador/validador independente do app (ACINQ/Keccak/RLP).
- Testes de precisão, totais, histórico e preservação do armazenamento ampliados para os 104 ativos (103 no teste público que separa Monero).
- Rótulos nos oito idiomas e presença dos novos glifos testados no LVGL.

Os resultados finais e os hashes da distribuição estão em [precious-metals-validation-2026-12-08.json](../../hardware/esp32/docs/precious-metals-validation-2026-12-08.json).

Durante a geração do pacote, nenhum app, ferramenta ou firmware foi instalado. Posteriormente, em 08/12/2026, a atualização autorizada foi realizada em uma ESP32-S3: somente a aplicação em `0x10000` foi gravada, com backup prévio e comparação byte a byte confirmando a preservação de `nvs`, `wallet_nvs` e da tabela de partições. A aplicação foi relida e corresponde ao firmware distribuído; a interface USB desapareceu após o reinício, conforme a política de alimentação.

Não houve assinatura com segredo do usuário nem transmissão de transação. Backups e identificadores do dispositivo permanecem privados e fora do Git. Os testes físicos dos fluxos do app/cold wallet e de aceitação em blockchain continuam pendentes para o usuário.
