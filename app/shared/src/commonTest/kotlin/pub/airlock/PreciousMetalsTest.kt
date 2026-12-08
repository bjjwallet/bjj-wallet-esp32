package pub.airlock

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import pub.airlock.ble.*
import pub.airlock.data.*
import pub.airlock.data.network.EvmEncoding
import pub.airlock.domain.*

class PreciousMetalsTest {
    // Independent snapshot from the issuer/RPC validation of 2026-12-08.
    private val validated =
        """
ethereum|PAXG|0x45804880de22913dafe09f4980848ece6ecbaf78|18
base|PAXG|0xe904AEA5E1b110c9174728fA2efFc8aeD19E98Ef|18
ethereum|XAUT|0x68749665FF8D2d112Fa859AA293F07A622782F38|6
bsc|XAUT|0x21cAef8A43163Eea865baeE23b9C2E327696A3bf|6
arbitrum|XAUt0|0x40461291347e1eCbb09499F3371D3f17f10d7159|6
polygon|XAUt0|0xF1815bd50389c46847f0Bda824eC8da914045D14|6
avalanche|XAUt0|0x2775d5105276781B4b85bA6eA6a6653bEeD1dd32|6
hyperevm|XAUt0|0xf4D9235269a96aaDaFc9aDAe454a0618eBE37949|6
ethereum|KAU|0x14DAB79fD7B7B3f748d434812Fd6a9Aac460EA52|18
ethereum|KAG|0x56Ba8B58B7d1f6d384A1C4dD553F39ebc8741B8e|18
ethereum|XAUM|0x2103E845C5E135493Bb6c2A4f0B8651956eA8682|18
bsc|XAUM|0x23AE4fd8E7844cdBc97775496eBd0E8248656028|18
hyperevm|XAUM|0x14F0DFC32e8af769961B31ba3e89389bD6797652|9
ethereum|XAGM|0x123ffe0a3C62878dcbee2742227dc8990058d9E1|9
ethereum|SilverNZ|0x0D4065979a081Be0C5832E307ca17675080687aA|18
polygon|SilverNZ|0x0D4065979a081Be0C5832E307ca17675080687aA|18
base|SilverNZ|0x0D4065979a081Be0C5832E307ca17675080687aA|18
    """
            .trimIndent()
            .lines()
            .map { it.split('|') }

    @Test
    fun catalogMatchesEveryValidatedDeploymentAndNothingPending() {
        val tokens = PreciousMetals.tokens
        assertEquals(17, tokens.size)
        assertEquals(8, tokens.map { it.symbol }.toSet().size)
        assertEquals(
            validated.map { it[0] to it[1] }.toSet(),
            tokens.map { it.coin to it.symbol }.toSet(),
        )
        for ((network, symbol, contract, decimals) in validated) {
            val token = tokens.single { it.coin == network && it.symbol == symbol }
            assertEquals(contract.lowercase(), token.contract.lowercase())
            assertEquals(decimals.toInt(), token.decimals)
            val asset = token.asset(evmAsset.copy(coin = network))
            val unit = Amount.display("1", token.decimals)
            assertEquals("1", Amount.atomic(unit, token.decimals))
            val transfer =
                EvmEncoding.payment(asset, "0x3535353535353535353535353535353535353535", unit)
            assertEquals(contract.lowercase(), transfer.first.lowercase())
            assertTrue(transfer.third.endsWith("1".padStart(64, '0')))
            assertNotNull(PreciousMetals.kind(asset))
            assertNull(PreciousMetals.kind(asset.copy(decimals = token.decimals + 1)))
            assertNull(PreciousMetals.kind(asset.copy(contract = "0x" + "0".repeat(40))))
            assertNull(PreciousMetals.kind(asset.copy(coin = "bitcoin")))
        }
        assertTrue(
            Stablecoins.tokens.none {
                it.symbol in
                    setOf("SLVT", "TXAG", "GRAMS", "ONSS", "AUXS", "fGLD", "fSLVR", "SLVon")
            }
        )
        assertEquals(9, tokens.single { it.coin == "hyperevm" && it.symbol == "XAUM" }.decimals)
        assertEquals(18, tokens.single { it.coin == "ethereum" && it.symbol == "XAUM" }.decimals)
    }

    @Test
    fun oldFirmwareCannotReceiveMetalSigningRequests() = runTest {
        for (token in PreciousMetals.tokens) for (version in listOf(null, 1, 2)) {
            val events = mutableListOf<String>()
            val asset =
                token.asset(
                    evmAsset.copy(
                        coin = token.coin,
                        derivationPath = PublicNetworks.path(token.coin, 0),
                    )
                )
            val payment =
                EvmEncoding.payment(asset, "0x3535353535353535353535353535353535353535", "1")
            val quote =
                TransferQuote(
                    asset,
                    "0x3535353535353535353535353535353535353535",
                    "1",
                    "0.001",
                    evmPlan =
                        EvmTransactionPlan(
                            EvmNetworks.chainIds.getValue(token.coin),
                            "0x0",
                            "0x1",
                            "0x11940",
                            payment.first,
                            payment.second,
                            payment.third,
                            l1Fee = if (token.coin == "base") "1" else null,
                            operatorFee = if (token.coin == "base") "0" else null,
                        ),
                )
            val connection =
                object : HardwareConnection {
                    override suspend fun discover() = emptyList<HardwareDevice>()

                    override suspend fun connect(id: String) = Unit

                    override suspend fun disconnect() {
                        events += "disconnect"
                    }

                    override suspend fun request(method: String, params: JsonObject): JsonElement {
                        events += method
                        return when (method) {
                            "verify_pin" -> buildJsonObject { put("accepted", true) }
                            "get_device_info" ->
                                buildJsonObject {
                                    put("evm_transfer_signing_version", 1)
                                    version?.let { put("precious_metals_signing_version", it) }
                                }
                            "evm_sign_transfer" -> {
                                assertEquals(token.symbol, params["asset"]!!.jsonPrimitive.content)
                                assertEquals(
                                    EvmNetworks.chainIds.getValue(token.coin).toString(),
                                    params["chain_id"]!!.jsonPrimitive.content,
                                )
                                // A simulated corrupt signature must still be rejected after
                                // capability validation.
                                JsonPrimitive("0x00")
                            }
                            else -> error("Unexpected RPC: $method")
                        }
                    }
                }
            val hardware = ProductionHardwareWallet(connection, Bip32PublicKeyDeriver())
            hardware.bindWalletDevice("public-fixture")
            val failure =
                assertFailsWith<InputException> {
                    hardware.withSigningAccessPin("Aa1234") {
                        hardware.signBrz(quote, "1".repeat(64), WalletMode.STANDARD)
                    }
                }
            assertEquals(version == 1, "evm_sign_transfer" in events)
            if (version != 1) assertEquals(InputError.INTEGRATION_UNAVAILABLE, failure.reason)
            assertEquals("disconnect", events.last())
        }
    }
}
