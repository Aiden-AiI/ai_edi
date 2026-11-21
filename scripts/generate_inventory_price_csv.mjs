import fs from "node:fs";
import path from "node:path";

const ROW_COUNT = 2_000_000;
const SOURCE_PATH = "/Users/xuling/Downloads/Incremental-EDI846_20261019_140040.csv";
const OUTPUT_PATH = path.resolve("outputs/inventory-price-sync/库存价格.csv");

const source = await fs.promises.readFile(SOURCE_PATH, "utf8");
const [header, ...sourceRows] = source.trimEnd().split(/\r?\n/);
if (sourceRows.length === 0) throw new Error("样例CSV没有数据行");

await fs.promises.mkdir(path.dirname(OUTPUT_PATH), { recursive: true });

const stream = fs.createWriteStream(OUTPUT_PATH, { encoding: "utf8" });
let bytesWritten = 0;

function write(text) {
  bytesWritten += Buffer.byteLength(text);
  return stream.write(text);
}

async function drain() {
  await new Promise((resolve) => stream.once("drain", resolve));
}

write(header + "\n");

for (let index = 1; index <= ROW_COUNT; index += 1) {
  const sourceRow = sourceRows[(index - 1) % sourceRows.length];
  const firstSeparator = sourceRow.indexOf(",");
  if (firstSeparator < 1) throw new Error(`样例CSV第${((index - 1) % sourceRows.length) + 2}行格式无效`);
  const partNumber = `AP${String(index).padStart(8, "0")}`;
  const row = partNumber + sourceRow.slice(firstSeparator) + "\n";

  if (!write(row)) await drain();
}

await new Promise((resolve, reject) => {
  stream.on("error", reject);
  stream.end(resolve);
});

console.log(JSON.stringify({ output: OUTPUT_PATH, rows: ROW_COUNT, bytes: bytesWritten }));
