# Monero mainnet e stagenet

A versão `2026.12.07-monero-mainnet1` habilita o fluxo de Monero mainnet no app Android/iOS e na cold wallet ESP32-S3. O recebimento, scanner local, saldo desbloqueado, histórico, construção wallet2, revisão física, assinatura CLSAG/Bulletproof+ e transmissão usam a rede selecionada. As quantidades de XMR conservam 12 casas decimais em strings inteiras/decimais, sem `Float`/`Double`.

## Dados existentes

- A atualização não altera o formato das seeds, PINs, frase de transação, pareamentos ou a tabela de partições.
- O app reconhece a rede do watch wallet/endereço já salvo. Carteiras stagenet permanecem stagenet até o usuário escolher Mainnet na tela de sincronização Monero.
- Trocar a rede arquiva, no mesmo cofre criptografado, o endereço, visualização, imagens assinadas, saldo, histórico, pendências e progresso da rede anterior. Retornar à rede restaura esses dados. O isolamento inclui carteira e modo STANDARD/HIDDEN.
- Novas configurações usam mainnet com firmware compatível. Hardware antigo fica restrito à rede que anuncia; a solicitação mainnet é recusada antes da exportação.
- Uma pendência usa a rede do endereço original da transação, inclusive depois de reiniciar o app. O app salva os bytes assinados antes de transmitir e tenta novamente sem pedir outra assinatura.

## Protocolo e autorização

`get_device_info` mantém as capacidades `monero_sync_version: 1`, `monero_receive_address_version: 1` e `monero_signing_version: 1`. A seleção nova é anunciada como:

```json
{
  "monero_network_selection_version": 2,
  "monero_networks": ["mainnet", "stagenet"],
  "monero_default_network": "mainnet",
  "monero_network": "stagenet"
}
```

`monero_network` conserva a semântica dos clientes antigos: comandos de visualização, recebimento e imagens sem `network` continuam stagenet. O app atualizado envia `network` explicitamente em todas as operações. A rede percorre a requisição BLE, a revisão imutável e o worker de assinatura. A resposta deve corresponder à carteira, modo e rede solicitados. A confirmação física mostra Mainnet/Stagenet também na exportação de endereço e de visualização.

A seed e a chave privada de gasto ficam na cold wallet. A chave privada de visualização só é exportada mediante aprovação e frase local; permanece no cofre criptografado e no runtime local, sem ser enviada ao nó. O pareamento seguro, PIN e aprovação física permanecem obrigatórios.

O app confere `get_info.nettype` antes de iniciar o scanner ou transmitir. Mainnet usa `https://xmr-node.cakewallet.com:18081`; stagenet usa `https://xmr.nodely.dev:38089`. Uma resposta de outra rede é recusada. Consultas sem dados de carteira confirmaram esses nós em 07/12/2026. [Contrato oficial do daemon](https://www.getmonero.org/resources/developer-guides/daemon-rpc.html).

## Limites e validação física

O assinador mantém seus limites existentes: endereço padrão, um destinatário, troco positivo, até 16 entradas, arquivo wallet2 v5 até 128 KiB e imagens de até 128 saídas/256 KiB por lote. Subendereços e endereços integrados não são habilitados por esta alteração.

Os testes usam fixtures públicas e transmissão simulada. O registro de builds, testes e hashes está em [monero-mainnet-validation-2026-12-07.json](../hardware/esp32/docs/monero-mainnet-validation-2026-12-07.json). A aceitação física permanece para o usuário:

1. Atualizar o app preservando seu cofre e instalar o firmware pelo modo normal do instalador, que grava só a aplicação quando a tabela é compatível.
2. Conferir carteiras, modos normal/oculto, PINs e pareamentos existentes. Não usar `--placa-nova` numa placa com carteiras.
3. Na sincronização Monero, selecionar Mainnet e conferir carteira, modo, rede e endereço no app e na cold. Autorizar visualização/imagens fisicamente e verificar recebimento, saldo desbloqueado e histórico.
4. Alternar para Stagenet e retornar à Mainnet, reiniciar o app e conferir a preservação dos dados de ambas as redes.
5. Revisar destinatário, valor e taxa na cold antes de qualquer envio real. Uma transferência real exige autorização específica do valor e destinatário; nenhuma foi realizada nesta implementação.

O firmware distribuído mantém USB apenas para alimentação durante a aplicação, console e agente USB desabilitados, partições `nvs`/`wallet_nvs` preservadas e recuperação física BOOT/reset disponível. Nenhum dispositivo foi instalado ou apagado e nenhum eFuse foi modificado durante este trabalho.
