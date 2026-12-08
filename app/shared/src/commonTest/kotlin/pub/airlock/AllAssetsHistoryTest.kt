package pub.airlock

import fr.acinq.bitcoin.Base58
import fr.acinq.bitcoin.Base58Check
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import pub.airlock.data.*
import pub.airlock.data.network.*
import pub.airlock.domain.*

/** Every registered deployment goes through the real production router and its protocol parser. */
class AllAssetsHistoryTest {
    private val hash = "a".repeat(64)
    private val evmOwner = "0x" + "11".repeat(20)
    private val other = "0x" + "22".repeat(20)
    private val solOwner = Base58.encode(ByteArray(32) { 1 })
    private val signature = Base58.encode(ByteArray(64) { 3 })
    private val tonOwner = "0:" + "11".repeat(32)
    private val tonPeer = "0:" + "22".repeat(32)
    private val tronOwner = Base58Check.encode(0x41.toByte(), ByteArray(20) { 1 })
    private val xrpOwner = "rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh"
    private val stellarOwner = "GAMNA2Q6NTZSUBLMEXLTIXYORE7OXJJBMEGIX7T2OXDAKIA7CCKN4RJV"

    private fun obj(body: JsonObjectBuilder.() -> Unit) = buildJsonObject(body)

    private fun arr(vararg values: JsonElement) = JsonArray(values.toList())

    private fun asset(coin: CoinDefinition): Asset {
        if (coin.coin in UtxoNetworks.supported)
            return utxoQuote(utxoVectors().first { utxoQuote(it).asset.coin == coin.coin }).asset
        val address =
            when (coin.coin) {
                "solana" -> solOwner
                "tron" -> tronOwner
                "ripple" -> xrpOwner
                "stellar" -> stellarOwner
                "ton" -> tonOwner
                "sui" -> "0x" + "11".repeat(32)
                "cardano" -> "addr1-public-test"
                else -> evmOwner
            }
        return Asset(
            "native-${coin.coin}",
            coin.coin,
            coin.coin,
            coin.symbol,
            coin.name,
            address,
            coin.icon,
            coin.decimals,
        )
    }

    @Test
    fun allRegisteredPublicAssetsReadExactLedgerAmountsIncludingValuesAboveJsSafeInteger() =
        runTest {
            val natives = CoinCatalog.coins.filter { it.coin != "monero" }.map(::asset)
            val assets =
                natives +
                    Stablecoins.tokens.map { token ->
                        token.asset(natives.single { it.coin == token.coin })
                    }
            assertEquals(103, assets.size)
            assets.forEach { assertTrue(HistoryCoverage.supports(it), "${it.coin}:${it.symbol}") }
            val monero = CoinCatalog.get("monero")
            assertTrue(
                HistoryCoverage.supports(
                    Asset(
                        "xmr",
                        "xmr",
                        "monero",
                        monero.symbol,
                        monero.name,
                        "local-watch-only",
                        monero.icon,
                        monero.decimals,
                    )
                )
            )
            for (asset in assets) {
                val raw = if (asset.decimals >= 12) "9007199254740993" else "1234567"
                val expected = Amount.display(raw, asset.decimals)
                val token = asset.contract.isNotEmpty()
                val ata =
                    if (asset.coin == "solana" && token)
                        Base58.encode(
                            SolanaTokenAddress.associated(
                                solOwner,
                                asset.contract,
                                SolanaNetwork.tokenProgram(asset),
                            )
                        )
                    else solOwner
                fun record() = obj {
                    put("transaction_hash", hash)
                    put("tx_hash", hash)
                    put("hash", "0x$hash")
                    put("txid", "0x$hash")
                    put("value", "-0.000000")
                }
                fun balanceRow(amount: String) = obj {
                    put("accountIndex", 1)
                    put("owner", solOwner)
                    put("mint", asset.contract)
                    put(
                        "uiTokenAmount",
                        obj {
                            put("amount", amount)
                            put("decimals", asset.decimals)
                        },
                    )
                }
                fun xrpNode(): JsonObject =
                    if (!token)
                        obj {
                            put(
                                "ModifiedNode",
                                obj {
                                    put("LedgerEntryType", "AccountRoot")
                                    put(
                                        "FinalFields",
                                        obj {
                                            put("Account", xrpOwner)
                                            put("Balance", raw)
                                        },
                                    )
                                    put("PreviousFields", obj { put("Balance", "0") })
                                },
                            )
                        }
                    else
                        obj {
                            put(
                                "ModifiedNode",
                                obj {
                                    put("LedgerEntryType", "RippleState")
                                    put(
                                        "FinalFields",
                                        obj {
                                            put(
                                                "Balance",
                                                obj {
                                                    put(
                                                        "currency",
                                                        asset.contract.substringBefore('.'),
                                                    )
                                                    put("value", expected)
                                                },
                                            )
                                            put("LowLimit", obj { put("issuer", xrpOwner) })
                                            put(
                                                "HighLimit",
                                                obj {
                                                    put(
                                                        "issuer",
                                                        asset.contract.substringAfter('.'),
                                                    )
                                                },
                                            )
                                        },
                                    )
                                    put(
                                        "PreviousFields",
                                        obj {
                                            put(
                                                "Balance",
                                                obj {
                                                    put(
                                                        "currency",
                                                        asset.contract.substringBefore('.'),
                                                    )
                                                    put("value", "0")
                                                },
                                            )
                                        },
                                    )
                                },
                            )
                        }
                fun utxo() = obj {
                    put("value", JsonPrimitive(raw.toLong()))
                    put(
                        "script_hex",
                        EvmEncoding.run { UtxoStrategy.script(asset.coin, asset.address).hex() },
                    )
                    put("recipient", asset.address)
                }
                val client =
                    HttpClient(
                        MockEngine { request ->
                            val path = request.url.encodedPath
                            val body =
                                if (request.method == HttpMethod.Post)
                                    Json.parseToJsonElement(
                                            request.body.toByteArray().decodeToString()
                                        )
                                        .jsonObject
                                else null
                            val method = body?.optionalText("method")
                            val result: JsonElement =
                                when {
                                    method == "eth_chainId" ->
                                        JsonPrimitive(
                                            EvmEncoding.hex(
                                                EvmNetworks.chainIds.getValue(asset.coin).toString()
                                            )
                                        )
                                    method == "eth_blockNumber" -> JsonPrimitive("0x2710")
                                    method == "eth_getLogs" -> {
                                        val topics =
                                            body!!
                                                .array("params")
                                                .single()
                                                .jsonObject
                                                .array("topics")
                                        if (topics.size == 2) arr()
                                        else
                                            arr(
                                                obj {
                                                    put("address", asset.contract)
                                                    put(
                                                        "topics",
                                                        arr(
                                                            JsonPrimitive(
                                                                PublicTransactionHistory
                                                                    .TRANSFER_TOPIC
                                                            ),
                                                            JsonPrimitive(
                                                                "0x" +
                                                                    "0".repeat(24) +
                                                                    other.drop(2)
                                                            ),
                                                            JsonPrimitive(
                                                                "0x" +
                                                                    "0".repeat(24) +
                                                                    evmOwner.drop(2)
                                                            ),
                                                        ),
                                                    )
                                                    put(
                                                        "data",
                                                        "0x" +
                                                            EvmEncoding.hex(raw)
                                                                .drop(2)
                                                                .padStart(64, '0'),
                                                    )
                                                    put("transactionHash", "0x$hash")
                                                    put("blockNumber", "0x2710")
                                                    put("logIndex", "0x1")
                                                    put("removed", false)
                                                }
                                            )
                                    }
                                    method == "eth_getTransactionByHash" ->
                                        obj {
                                            put("hash", "0x$hash")
                                            put("from", other)
                                            put("to", evmOwner)
                                            put("value", EvmEncoding.hex(raw))
                                            put("blockNumber", "0x2710")
                                        }
                                    method == "eth_getTransactionReceipt" ->
                                        obj {
                                            put("transactionHash", "0x$hash")
                                            put("status", "0x1")
                                        }
                                    method == "getGenesisHash" ->
                                        JsonPrimitive(SolanaHistory.MAINNET_GENESIS)
                                    method == "getTokenAccountsByOwner" ->
                                        obj { put("value", arr(obj { put("pubkey", ata) })) }
                                    method == "getSignaturesForAddress" ->
                                        arr(
                                            obj {
                                                put("signature", signature)
                                                put("slot", 1)
                                            }
                                        )
                                    method == "getTransaction" ->
                                        obj {
                                            put(
                                                "transaction",
                                                obj {
                                                    put("signatures", arr(JsonPrimitive(signature)))
                                                    put(
                                                        "message",
                                                        obj {
                                                            put(
                                                                "accountKeys",
                                                                arr(
                                                                    obj { put("pubkey", solOwner) },
                                                                    obj { put("pubkey", ata) },
                                                                ),
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                            put(
                                                "meta",
                                                obj {
                                                    put("err", JsonNull)
                                                    put("fee", 0)
                                                    put(
                                                        "preBalances",
                                                        arr(JsonPrimitive(0), JsonPrimitive(0)),
                                                    )
                                                    put(
                                                        "postBalances",
                                                        arr(
                                                            JsonPrimitive(raw.toLong()),
                                                            JsonPrimitive(0),
                                                        ),
                                                    )
                                                    put("preTokenBalances", arr(balanceRow("0")))
                                                    put("postTokenBalances", arr(balanceRow(raw)))
                                                },
                                            )
                                        }
                                    method == "account_tx" ->
                                        obj {
                                            put(
                                                "result",
                                                obj {
                                                    put("account", xrpOwner)
                                                    put(
                                                        "transactions",
                                                        arr(
                                                            obj {
                                                                put("validated", true)
                                                                put(
                                                                    "tx",
                                                                    obj {
                                                                        put("hash", hash)
                                                                        put("Account", "peer")
                                                                        put("Fee", "0")
                                                                    },
                                                                )
                                                                put(
                                                                    "meta",
                                                                    obj {
                                                                        put(
                                                                            "TransactionResult",
                                                                            "tesSUCCESS",
                                                                        )
                                                                        put(
                                                                            "AffectedNodes",
                                                                            arr(xrpNode()),
                                                                        )
                                                                    },
                                                                )
                                                            }
                                                        ),
                                                    )
                                                },
                                            )
                                        }
                                    request.url.host == "api.blockchair.com" ->
                                        obj {
                                            put("context", obj { put("code", 200) })
                                            put(
                                                "data",
                                                obj {
                                                    if (path.contains("/address/"))
                                                        put(
                                                            asset.address,
                                                            obj {
                                                                put(
                                                                    "address",
                                                                    obj {
                                                                        put(
                                                                            "script_hex",
                                                                            utxo()
                                                                                .text("script_hex"),
                                                                        )
                                                                        put("transaction_count", 1)
                                                                    },
                                                                )
                                                                put(
                                                                    "transactions",
                                                                    arr(JsonPrimitive(hash)),
                                                                )
                                                            },
                                                        )
                                                    else
                                                        put(
                                                            hash,
                                                            obj {
                                                                put(
                                                                    "transaction",
                                                                    obj {
                                                                        put("hash", hash)
                                                                        put("block_id", 1)
                                                                        put("fee", 0)
                                                                    },
                                                                )
                                                                put("inputs", arr())
                                                                put("outputs", arr(utxo()))
                                                            },
                                                        )
                                                },
                                            )
                                        }
                                    request.url.host in
                                        setOf("blockstream.info", "mempool.space") ->
                                        arr(
                                            obj {
                                                put("txid", hash)
                                                put("vin", arr())
                                                put(
                                                    "vout",
                                                    arr(
                                                        obj {
                                                            put("value", raw.toLong())
                                                            put(
                                                                "scriptpubkey",
                                                                utxo().text("script_hex"),
                                                            )
                                                            put(
                                                                "scriptpubkey_address",
                                                                asset.address,
                                                            )
                                                        }
                                                    ),
                                                )
                                                put("status", obj { put("confirmed", true) })
                                            }
                                        )
                                    path.contains("internal-transactions") ->
                                        obj {
                                            put("items", arr())
                                            put("next_page_params", JsonNull)
                                        }
                                    request.url.host.endsWith("blockscout.com") ->
                                        obj {
                                            put("items", arr(record()))
                                            put("next_page_params", JsonNull)
                                        }
                                    path.contains("etherscan/api") &&
                                        request.url.parameters["action"] == "txlistinternal" ->
                                        obj {
                                            put("status", "0")
                                            put("result", arr())
                                        }
                                    path.contains("etherscan/api") ->
                                        obj {
                                            put("status", "1")
                                            put("result", arr(record()))
                                        }
                                    path.contains("indexed/internal-calls") ->
                                        obj {
                                            put("success", true)
                                            put("internal_calls", arr())
                                            put("has_more", false)
                                        }
                                    path.contains("indexed/transactions") ->
                                        obj {
                                            put("success", true)
                                            put(
                                                "transactions",
                                                arr(obj { put("tx_hash", "0x$hash") }),
                                            )
                                            put("total", 1)
                                        }
                                    path.startsWith("/transaction/") -> arr(record())
                                    path.contains("/effects") ->
                                        obj {
                                            put(
                                                "_embedded",
                                                obj {
                                                    put(
                                                        "records",
                                                        arr(
                                                            obj {
                                                                put("account", stellarOwner)
                                                                put("type", "account_credited")
                                                                put(
                                                                    "asset_type",
                                                                    if (token) "credit_alphanum4"
                                                                    else "native",
                                                                )
                                                                if (token) {
                                                                    put(
                                                                        "asset_code",
                                                                        asset.contract
                                                                            .substringBefore(':'),
                                                                    )
                                                                    put(
                                                                        "asset_issuer",
                                                                        asset.contract
                                                                            .substringAfter(':'),
                                                                    )
                                                                }
                                                                put("amount", expected)
                                                                put("paging_token", "123-1")
                                                                put("id", "123-1")
                                                            }
                                                        ),
                                                    )
                                                },
                                            )
                                        }
                                    path.contains("/operations/") ->
                                        obj {
                                            put("transaction_hash", hash)
                                            put("from", "peer")
                                            put("to", stellarOwner)
                                        }
                                    path.endsWith("address_txs") ->
                                        arr(obj { put("tx_hash", hash) })
                                    path.endsWith("tx_info") ->
                                        arr(
                                            obj {
                                                put("tx_hash", hash)
                                                put("fee", 0)
                                            }
                                        )
                                    path.endsWith("tx_utxos") ->
                                        arr(
                                            obj {
                                                put("tx_hash", hash)
                                                put("inputs", arr())
                                                put(
                                                    "outputs",
                                                    arr(
                                                        obj {
                                                            put(
                                                                "payment_addr",
                                                                obj { put("bech32", asset.address) },
                                                            )
                                                            put(
                                                                "value",
                                                                if (token) "2000000" else raw,
                                                            )
                                                            put(
                                                                "asset_list",
                                                                if (!token) arr()
                                                                else
                                                                    arr(
                                                                        obj {
                                                                            put(
                                                                                "policy_id",
                                                                                asset.contract.take(
                                                                                    56
                                                                                ),
                                                                            )
                                                                            put(
                                                                                "asset_name",
                                                                                asset.contract.drop(
                                                                                    56
                                                                                ),
                                                                            )
                                                                            put("quantity", raw)
                                                                        }
                                                                    ),
                                                            )
                                                        }
                                                    ),
                                                )
                                            }
                                        )
                                    path.endsWith("graphql") ->
                                        obj {
                                            put(
                                                "data",
                                                obj {
                                                    put(
                                                        "transactions",
                                                        obj {
                                                            put(
                                                                "pageInfo",
                                                                obj {
                                                                    put("hasPreviousPage", false)
                                                                    put("startCursor", JsonNull)
                                                                },
                                                            )
                                                            put(
                                                                "nodes",
                                                                arr(
                                                                    obj {
                                                                        put("digest", signature)
                                                                        put(
                                                                            "effects",
                                                                            obj {
                                                                                put(
                                                                                    "status",
                                                                                    "SUCCESS",
                                                                                )
                                                                                put(
                                                                                    "gasEffects",
                                                                                    obj {
                                                                                        put(
                                                                                            "gasObject",
                                                                                            obj {
                                                                                                put(
                                                                                                    "owner",
                                                                                                    obj {
                                                                                                        put(
                                                                                                            "address",
                                                                                                            obj {
                                                                                                                put(
                                                                                                                    "address",
                                                                                                                    other,
                                                                                                                )
                                                                                                            },
                                                                                                        )
                                                                                                    },
                                                                                                )
                                                                                            },
                                                                                        )
                                                                                        put(
                                                                                            "gasSummary",
                                                                                            obj {
                                                                                                put(
                                                                                                    "computationCost",
                                                                                                    "0",
                                                                                                )
                                                                                                put(
                                                                                                    "storageCost",
                                                                                                    "0",
                                                                                                )
                                                                                                put(
                                                                                                    "storageRebate",
                                                                                                    "0",
                                                                                                )
                                                                                            },
                                                                                        )
                                                                                    },
                                                                                )
                                                                                put(
                                                                                    "balanceChanges",
                                                                                    obj {
                                                                                        put(
                                                                                            "pageInfo",
                                                                                            obj {
                                                                                                put(
                                                                                                    "hasNextPage",
                                                                                                    false,
                                                                                                )
                                                                                            },
                                                                                        )
                                                                                        put(
                                                                                            "nodes",
                                                                                            arr(
                                                                                                obj {
                                                                                                    put(
                                                                                                        "amount",
                                                                                                        raw,
                                                                                                    )
                                                                                                    put(
                                                                                                        "coinType",
                                                                                                        obj {
                                                                                                            put(
                                                                                                                "repr",
                                                                                                                asset
                                                                                                                    .contract
                                                                                                                    .ifEmpty {
                                                                                                                        "0x2::sui::SUI"
                                                                                                                    },
                                                                                                            )
                                                                                                        },
                                                                                                    )
                                                                                                    put(
                                                                                                        "owner",
                                                                                                        obj {
                                                                                                            put(
                                                                                                                "address",
                                                                                                                asset
                                                                                                                    .address,
                                                                                                            )
                                                                                                        },
                                                                                                    )
                                                                                                }
                                                                                            ),
                                                                                        )
                                                                                    },
                                                                                )
                                                                            },
                                                                        )
                                                                    }
                                                                ),
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                        }
                                    path.contains("/walletsolidity/") ->
                                        obj {
                                            put("id", hash)
                                            put(
                                                "log",
                                                arr(
                                                    obj {
                                                        put(
                                                            "address",
                                                            Base58Check.decode(asset.contract)
                                                                .second
                                                                .let {
                                                                    EvmEncoding.run { it.hex() }
                                                                },
                                                        )
                                                        put(
                                                            "topics",
                                                            arr(
                                                                JsonPrimitive(
                                                                    PublicTransactionHistory
                                                                        .TRANSFER_TOPIC
                                                                        .drop(2)
                                                                ),
                                                                JsonPrimitive(
                                                                    "0".repeat(24) + "02".repeat(20)
                                                                ),
                                                                JsonPrimitive(
                                                                    "0".repeat(24) + "01".repeat(20)
                                                                ),
                                                            ),
                                                        )
                                                        put(
                                                            "data",
                                                            EvmEncoding.hex(raw)
                                                                .drop(2)
                                                                .padStart(64, '0'),
                                                        )
                                                    }
                                                ),
                                            )
                                        }
                                    request.url.host == "apilist.tronscanapi.com" ->
                                        obj { put("data", arr()) }
                                    path.startsWith("/v1/accounts/") ->
                                        obj {
                                            put("success", true)
                                            put("meta", obj {})
                                            put(
                                                "data",
                                                if (token)
                                                    arr(
                                                        obj {
                                                            put("transaction_id", hash)
                                                            put(
                                                                "token_info",
                                                                obj {
                                                                    put("address", asset.contract)
                                                                    put("decimals", asset.decimals)
                                                                },
                                                            )
                                                            put("from", "peer")
                                                            put("to", tronOwner)
                                                            put("value", "-0.000000")
                                                        }
                                                    )
                                                else
                                                    arr(
                                                        obj {
                                                            put("txID", hash)
                                                            put(
                                                                "ret",
                                                                arr(
                                                                    obj {
                                                                        put(
                                                                            "contractRet",
                                                                            "SUCCESS",
                                                                        )
                                                                    }
                                                                ),
                                                            )
                                                            put(
                                                                "raw_data",
                                                                obj {
                                                                    put(
                                                                        "contract",
                                                                        arr(
                                                                            obj {
                                                                                put(
                                                                                    "type",
                                                                                    "TransferContract",
                                                                                )
                                                                                put(
                                                                                    "parameter",
                                                                                    obj {
                                                                                        put(
                                                                                            "value",
                                                                                            obj {
                                                                                                put(
                                                                                                    "owner_address",
                                                                                                    "41" +
                                                                                                        "02"
                                                                                                            .repeat(
                                                                                                                20
                                                                                                            ),
                                                                                                )
                                                                                                put(
                                                                                                    "to_address",
                                                                                                    "41" +
                                                                                                        "01"
                                                                                                            .repeat(
                                                                                                                20
                                                                                                            ),
                                                                                                )
                                                                                                put(
                                                                                                    "amount",
                                                                                                    raw
                                                                                                        .toLong(),
                                                                                                )
                                                                                            },
                                                                                        )
                                                                                    },
                                                                                )
                                                                            }
                                                                        ),
                                                                    )
                                                                },
                                                            )
                                                        }
                                                    ),
                                            )
                                        }
                                    path.startsWith("/api/v3/") ->
                                        obj {
                                            val h =
                                                Base64.Default.encode(
                                                    ByteArray(32) { 0xaa.toByte() }
                                                )
                                            if (token)
                                                put(
                                                    "jetton_transfers",
                                                    arr(
                                                        obj {
                                                            put("source", tonPeer)
                                                            put("destination", tonOwner)
                                                            put(
                                                                "jetton_master",
                                                                TonPayment.canonicalAddress(
                                                                    asset.contract
                                                                ),
                                                            )
                                                            put("amount", raw)
                                                            put("transaction_hash", h)
                                                            put("transaction_lt", "1")
                                                            put("transaction_aborted", false)
                                                        }
                                                    ),
                                                )
                                            else
                                                put(
                                                    "transactions",
                                                    arr(
                                                        obj {
                                                            put("account", tonOwner)
                                                            put("hash", h)
                                                            put(
                                                                "description",
                                                                obj { put("aborted", false) },
                                                            )
                                                            put(
                                                                "in_msg",
                                                                obj {
                                                                    put("source", tonPeer)
                                                                    put("value", raw)
                                                                },
                                                            )
                                                            put("out_msgs", arr())
                                                        }
                                                    ),
                                                )
                                        }
                                    else ->
                                        error(
                                            "Unrecognized request: ${request.method} ${request.url}"
                                        )
                                }
                            val envelope =
                                if (method != null && method != "account_tx")
                                    obj {
                                        put("jsonrpc", "2.0")
                                        put("id", 1)
                                        put("result", result)
                                    }
                                else result
                            respond(
                                envelope.toString(),
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    ) {
                        install(ContentNegotiation) { json() }
                    }
                try {
                    val network = ProductionWalletNetwork(client, snapshot = { VaultSnapshot() })
                    val page = network.transactionHistory(asset)
                    assertEquals(
                        expected,
                        page.transfers.single().amount,
                        "${asset.coin}:${asset.symbol}",
                    )
                    assertTrue(page.transfers.single().incoming, "${asset.coin}:${asset.symbol}")
                    assertEquals(TransferStatus.CONFIRMED, page.transfers.single().status)
                } finally {
                    client.close()
                }
            }
        }
}
