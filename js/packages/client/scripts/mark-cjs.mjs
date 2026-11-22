// The packages are "type": "module"; mark a CommonJS build folder so Node loads its *.js files as CommonJS.
// Usage: node mark-cjs.mjs [dir]   (default: ./dist/cjs relative to the working directory)
import { writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
const dir = resolve(process.cwd(), process.argv[2] ?? './dist/cjs');
writeFileSync(resolve(dir, 'package.json'), JSON.stringify({ type: 'commonjs' }) + '\n');
