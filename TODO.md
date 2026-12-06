# TODO

- [ ] **Monero na rede principal — Android, iOS e hardware**

  > O Monero também precisa funcionar na rede principal, com XMR real. Corrija no Android, iOS e hardware sem perder as carteiras e os dados existentes.

  Escopo: habilitar e validar o fluxo mainnet completo de recebimento, sincronização, saldo, histórico, revisão, assinatura física e transmissão, mantendo as 12 casas decimais do XMR.

  Preservação: manter seeds, carteiras normais e ocultas, endereços, PINs, pareamentos, histórico, pendências e configurações. Preservar as partições `nvs` e `wallet_nvs`; não apagar a flash nem alterar eFuses.

  Compatibilidade: separar os dados e a identificação de mainnet e stagenet; não reinterpretar nem sobrescrever carteiras stagenet existentes como mainnet. Preservar a confirmação física e o pareamento seguro do Monero.

  Aceite: testes de precisão, isolamento entre redes e persistência; compilação Android/iOS e firmware; pacote atualizado com hashes; conferência física sem expor segredos. Uma transferência real somente mediante autorização específica do valor e destinatário.

  **Status:** pendente. O instalador atual continua com o fluxo Monero em stagenet; este TODO não significa que o suporte mainnet já foi implementado.
