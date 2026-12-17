// Type-check the A3 browser fixtures (*.ts, *.vue here) against the current web sources; `pnpm typecheck` runs it.
// Nothing compiled them before: a removed form import and a changed login signature went unnoticed for 12 days
// (issues #19, #20). Like run.py, copy them under web/node_modules so bare imports resolve the way Vite resolves them.
import { copyFileSync, mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { spawnSync } from 'node:child_process'
import { dirname, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const web = resolve(here, '../../../web')
const copy = join(web, 'node_modules/.a3-typecheck')
const files = readdirSync(here).filter((name) => /\.(ts|vue)$/.test(name))

rmSync(copy, { recursive: true, force: true })
mkdirSync(copy, { recursive: true })
try {
  for (const name of files) copyFileSync(join(here, name), join(copy, name))
  writeFileSync(join(copy, 'tsconfig.json'), JSON.stringify({
    extends: '../../tsconfig.app.json',
    compilerOptions: { tsBuildInfoFile: './tsconfig.tsbuildinfo' },
    include: ['../../src/**/*.d.ts', ...files.map((name) => `./${name}`)],
  }))
  const result = spawnSync(process.execPath, [join(web, 'node_modules/vue-tsc/bin/vue-tsc.js'), '--noEmit', '-p', join(copy, 'tsconfig.json')],
    { cwd: web, encoding: 'utf8' })
  // Report the fixture's real location, not the temporary copy.
  const output = `${result.stdout ?? ''}${result.stderr ?? ''}`.replaceAll('node_modules/.a3-typecheck/', `${relative(web, here).split(sep).join('/')}/`)
  if (output) process.stdout.write(output)
  if (result.error) throw result.error
  process.exitCode = result.status ?? 1
} finally {
  rmSync(copy, { recursive: true, force: true })
}
