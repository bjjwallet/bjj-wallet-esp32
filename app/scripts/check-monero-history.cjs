// Offline check of the decoder in the actual bundled engine, with public synthetic quantities.
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const path = require('node:path');
const engine = fs.readFileSync(path.join(__dirname, '../shared/src/commonMain/composeResources/files/monero/engine.js'), 'utf8');
const context = vm.createContext({ TextDecoder, btoa, atob });
vm.runInContext(engine.replace(/\}\)\(\);\s*$/, 'globalThis.decodeFixture = readVerifiedTransfers;})();'), context);
const hashA = 'a'.repeat(64), hashB = 'b'.repeat(64);
const result = context.decodeFixture(`{"blocks":[{"txs":[{"hash":"${hashA}","isConfirmed":true,"incomingTransfers":[{"amount":9007199254740993},{"amount":1}]},{"hash":"${hashB}","isConfirmed":true,"outgoingTransfer":{"amount":18446744073709551615}}]}]}`);
assert.equal(result.length, 2);
assert.equal(result[0].amountAtomic, '9007199254740994');
assert.equal(result[1].amountAtomic, '18446744073709551615');
assert.equal(result[1].incoming, false);
assert.throws(() => context.decodeFixture('{"blocks":[{"txs":[{"isConfirmed":true,"outgoingTransfer":{"amount":"NaN"}}]}]}'));
console.log('Monero engine history: exact incoming/outgoing uint64 quantities verified.');
