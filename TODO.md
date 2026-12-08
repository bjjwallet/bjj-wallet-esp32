# TODO

- [ ] **Monero na rede principal — Android, iOS e hardware**

  > O Monero também precisa funcionar na rede principal, com XMR real. Corrija no Android, iOS e hardware sem perder as carteiras e os dados existentes.

  Escopo: habilitar e validar o fluxo mainnet completo de recebimento, sincronização, saldo, histórico, revisão, assinatura física e transmissão, mantendo as 12 casas decimais do XMR.

  Preservação: manter seeds, carteiras normais e ocultas, endereços, PINs, pareamentos, histórico, pendências e configurações. Preservar as partições `nvs` e `wallet_nvs`; não apagar a flash nem alterar eFuses.

  Compatibilidade: separar os dados e a identificação de mainnet e stagenet; não reinterpretar nem sobrescrever carteiras stagenet existentes como mainnet. Preservar a confirmação física e o pareamento seguro do Monero.

  Aceite: testes de precisão, isolamento entre redes e persistência; compilação Android/iOS e firmware; pacote atualizado com hashes; conferência física sem expor segredos. Uma transferência real somente mediante autorização específica do valor e destinatário.

  **Status em 07/12/2026:** implementação mainnet/stagenet concluída no app Android/iOS e no firmware `2026.12.07-monero-mainnet1`. A aceitação física permanece pendente para o usuário, conforme solicitado. Não houve instalação nem transferência real nesta entrega.

  - [x] Seleção explícita de rede e fluxo de recebimento, scanner, saldo, histórico, revisão, assinatura e transmissão.
  - [x] Preservação e isolamento de dados legados de stagenet, por carteira e modo normal/oculto, incluindo pendências.
  - [x] Testes de precisão, rede incorreta, persistência, assinatura e retomada; suíte compartilhada completa, CTest e Rust aprovados.
  - [x] Android, iOS compartilhado/dispositivo e simulador, aplicativo iOS completo no Xcode e firmware compilados.
  - [x] Pacote de distribuição atualizado com hashes e auditorias de USB/política, sem alterar partições.
  - [ ] Testes físicos do app/cold wallet e aceitação em mainnet pelo usuário. Transferência real somente com autorização específica.

  [Implementação, compatibilidade e roteiro físico](docs/MONERO_MAINNET.md) · [Registro de validação e hashes](hardware/esp32/docs/monero-mainnet-validation-2026-12-07.json).
