import assert from 'node:assert/strict'
import { readdirSync, readFileSync } from 'node:fs'
import { join, relative } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import ts from 'typescript'
import { parse } from 'vue/compiler-sfc'

const srcDir = fileURLToPath(new URL('../src', import.meta.url))

/**
 * 例外白名单：key 为相对 web/src 的 POSIX 路径，value 必须写清原因。
 * 原则上所有调用 useTable( 的 .vue 都应配齐 <TableEmpty 和 v-if 含 error 的 <el-pagination。
 */
const ALLOWLIST = new Map([
  // 例：['views/example/index.vue', '原因说明'],
])

function walkVueFiles(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name)
    if (entry.isDirectory()) walkVueFiles(full, out)
    else if (entry.name.endsWith('.vue')) out.push(full)
  }
  return out
}

/** 用 TS AST 统计真实的 useTable( 与 useSeekTable( 调用次数，忽略注释与字符串 */
function countTableCalls(code, filename) {
  const counts = { table: 0, seek: 0 }
  if (!code) return counts
  const sf = ts.createSourceFile(`${filename}.ts`, code, ts.ScriptTarget.Latest, false, ts.ScriptKind.TS)
  const visit = (node) => {
    if (ts.isCallExpression(node) && ts.isIdentifier(node.expression)) {
      if (node.expression.text === 'useTable') counts.table += 1
      else if (node.expression.text === 'useSeekTable') counts.seek += 1
    }
    ts.forEachChild(node, visit)
  }
  visit(sf)
  return counts
}

function hasErrorGuard(node) {
  const ifDir = (node.props ?? []).find((p) => p.type === 7 && p.name === 'if')
  const exp = ifDir?.exp?.content ?? ''
  return /error/i.test(exp) && (/!/.test(exp) || /===\s*null|==\s*null/.test(exp))
}

function hasPaginationClass(node) {
  const clsAttr = (node.props ?? []).find((p) => p.type === 6 && p.name === 'class')
  if (clsAttr && /\b(seek-)?pagination\b/.test(clsAttr.value?.content ?? '')) return true
  const clsBind = (node.props ?? []).find((p) => p.type === 7 && p.name === 'bind' && p.arg?.content === 'class')
  return Boolean(clsBind && /\b(seek-)?pagination\b/.test(clsBind.exp?.content ?? ''))
}

function collectTemplateStats(ast) {
  const stats = { tableEmpty: 0, guardedPagination: 0, guardedSeekPagination: 0, staleEmptyTextOnTable: [] }
  if (!ast) return stats

  function hasTableEmptyDescendant(node) {
    if (!node) return false
    if (node.type === 1 && (node.tag === 'TableEmpty' || node.tag === 'table-empty')) return true
    for (const child of node.children ?? []) {
      if (hasTableEmptyDescendant(child)) return true
    }
    for (const branch of node.branches ?? []) {
      if (hasTableEmptyDescendant(branch)) return true
    }
    return false
  }

  function visit(node) {
    if (!node) return
    if (node.type === 1) {
      if (node.tag === 'TableEmpty' || node.tag === 'table-empty') {
        stats.tableEmpty += 1
      }
      if (node.tag === 'el-pagination' || node.tag === 'ElPagination') {
        if (hasErrorGuard(node)) stats.guardedPagination += 1
      } else if (hasPaginationClass(node) && hasErrorGuard(node)) {
        stats.guardedSeekPagination += 1
      }
      if (hasTableEmptyDescendant(node) && ['el-table', 'ElTable', 'ChangeTable', 'ProductionTable', 'VirtualDataTable'].includes(node.tag)) {
        const deadAttr = (node.props ?? []).find(
          (p) => (p.type === 6 && p.name === 'empty-text') || (p.type === 7 && p.name === 'bind' && p.arg?.content === 'empty-text'),
        )
        if (deadAttr) stats.staleEmptyTextOnTable.push(node.tag)
      }
    }
    for (const child of node.children ?? []) visit(child)
    for (const branch of node.branches ?? []) visit(branch)
  }

  visit(ast)
  return stats
}

test('静态检查：所有调用 useTable( / useSeekTable( 的 .vue 都配齐 <TableEmpty 和失败隐藏翻页', () => {
  const files = walkVueFiles(srcDir).sort()
  const failures = []
  let matchedFiles = 0
  let matchedTableCalls = 0
  let matchedSeekCalls = 0
  const seenAllowed = new Set()

  for (const file of files) {
    const rel = relative(srcDir, file).replaceAll('\\', '/')
    const source = readFileSync(file, 'utf8')
    const { descriptor, errors } = parse(source, { filename: file })
    assert.equal(errors.length, 0, `${rel} SFC 解析失败：${errors[0]?.message}`)

    const s1 = countTableCalls(descriptor.script?.content, file)
    const s2 = countTableCalls(descriptor.scriptSetup?.content, file)
    const tableCalls = s1.table + s2.table
    const seekCalls = s1.seek + s2.seek
    const totalCalls = tableCalls + seekCalls
    if (totalCalls === 0) continue
    matchedFiles += 1
    matchedTableCalls += tableCalls
    matchedSeekCalls += seekCalls
    if (ALLOWLIST.has(rel)) {
      seenAllowed.add(rel)
      assert.ok(ALLOWLIST.get(rel)?.trim(), `白名单 ${rel} 必须写清原因`)
      continue
    }

    const stats = collectTemplateStats(descriptor.template?.ast)
    if (stats.tableEmpty < totalCalls) {
      failures.push(`${rel}：useTable/useSeekTable 调用 ${totalCalls} 次，但只有 ${stats.tableEmpty} 个 <TableEmpty>`)
    }
    if (stats.guardedPagination < tableCalls) {
      failures.push(`${rel}：useTable 调用 ${tableCalls} 次，但只有 ${stats.guardedPagination} 个 v-if 含 !error 的 <el-pagination>`)
    }
    if (stats.guardedSeekPagination < seekCalls) {
      failures.push(`${rel}：useSeekTable 调用 ${seekCalls} 次，但只有 ${stats.guardedSeekPagination} 个 v-if 含 !error 的翻页容器`)
    }
    if (stats.staleEmptyTextOnTable.length > 0) {
      failures.push(`${rel}：已使用 <TableEmpty> 的 ${stats.staleEmptyTextOnTable.join(', ')} 仍残留 empty-text 属性`)
    }
  }

  for (const rel of ALLOWLIST.keys()) {
    assert.ok(seenAllowed.has(rel), `白名单项 ${rel} 已不再调用 useTable/useSeekTable，请清理`)
  }
  assert.ok(matchedFiles >= 37, `应至少扫到 37 个调用 useTable/useSeekTable 的 .vue，实际 ${matchedFiles}`)
  assert.ok(matchedTableCalls >= 44, `应至少扫到 44 处 useTable 调用，实际 ${matchedTableCalls}`)
  assert.ok(matchedSeekCalls >= 1, `应至少扫到 1 处 useSeekTable 调用，实际 ${matchedSeekCalls}`)
  assert.deepEqual(failures, [], `以下 useTable/useSeekTable 页面缺少失败空态或分页保护：\n${failures.join('\n')}`)
})
