import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import ts from 'typescript'
import { createRenderer, defineComponent, h } from 'vue'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'

function compileSfc(filePath) {
  const source = readFileSync(filePath, 'utf8')
  const { descriptor, errors } = parse(source, { filename: filePath })
  if (errors.length > 0) throw errors[0]
  const id = `test-${filePath.replace(/[^a-zA-Z0-9]/g, '-')}`
  const script = compileScript(descriptor, { id, inlineTemplate: false })
  const template = compileTemplate({
    source: descriptor.template?.content ?? '',
    filename: filePath,
    id,
    compilerOptions: {
      bindingMetadata: script.bindings,
      expressionPlugins: ['typescript'],
    },
  })
  if (template.errors.length > 0) throw template.errors[0]
  const combined = `
    ${script.content.replace(/export\s+default\s+/, 'const __sfc__ = ')}
    ${template.code.replace(/export\s+function\s+render/, 'function __render__')}
    __sfc__.render = __render__
    export default __sfc__
  `
  return ts.transpileModule(combined, {
    fileName: `${filePath}.ts`,
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
      verbatimModuleSyntax: false,
    },
  }).outputText
}

registerHooks({
  load(url, context, nextLoad) {
    if (url.startsWith('file://') && url.endsWith('.vue')) {
      return { format: 'module', source: compileSfc(fileURLToPath(url)), shortCircuit: true }
    }
    return nextLoad(url, context)
  },
})

const { default: TableEmpty } = await import('../src/components/TableEmpty.vue')

function createNode(tag) {
  return { tag, props: {}, children: [], text: '', parent: null }
}

const renderer = createRenderer({
  patchProp(el, key, _prev, next) { el.props[key] = next },
  insert(child, parent, anchor = null) {
    if (child.parent) {
      const idx = child.parent.children.indexOf(child)
      if (idx >= 0) child.parent.children.splice(idx, 1)
    }
    child.parent = parent
    if (anchor) {
      const idx = parent.children.indexOf(anchor)
      if (idx >= 0) {
        parent.children.splice(idx, 0, child)
        return
      }
    }
    parent.children.push(child)
  },
  remove(child) {
    if (!child.parent) return
    const idx = child.parent.children.indexOf(child)
    if (idx >= 0) child.parent.children.splice(idx, 1)
    child.parent = null
  },
  createElement: (tag) => createNode(tag),
  createText: (text) => ({ tag: '#text', props: {}, children: [], text: String(text), parent: null }),
  createComment: (text) => ({ tag: '#comment', props: {}, children: [], text: String(text), parent: null }),
  setText(node, text) { node.text = String(text) },
  setElementText(node, text) { node.children = []; node.text = String(text) },
  parentNode: (node) => node.parent,
  nextSibling(node) {
    if (!node.parent) return null
    const idx = node.parent.children.indexOf(node)
    return idx >= 0 ? (node.parent.children[idx + 1] ?? null) : null
  },
})

function collectText(node) {
  if (!node || node.tag === '#comment') return ''
  if (node.tag === '#text') return node.text
  return (node.text || '') + node.children.map(collectText).join('')
}

function findNodes(node, predicate, out = []) {
  if (!node) return out
  if (predicate(node)) out.push(node)
  for (const child of node.children ?? []) findNodes(child, predicate, out)
  return out
}

function mountTableEmpty(props) {
  let retries = 0
  const ElButton = defineComponent({
    name: 'ElButton',
    emits: ['click'],
    setup(_p, { slots, emit, attrs }) {
      return () => h('button', { ...attrs, onClick: () => emit('click') }, slots.default?.())
    },
  })
  const root = createNode('root')
  const app = renderer.createApp(defineComponent({
    setup() {
      return () => h(TableEmpty, { ...props, onRetry: () => { retries += 1 } })
    },
  }))
  app.component('ElButton', ElButton)
  app.mount(root)
  return { root, getRetries: () => retries, unmount: () => app.unmount() }
}

test('TableEmpty：有 error 时显示失败原因和「重试」，点击触发 retry', () => {
  const vm = mountTableEmpty({ error: '连接超时', text: '暂无数据' })
  const text = collectText(vm.root)
  assert.ok(text.includes('没取到数据：连接超时'))
  assert.ok(!text.includes('暂无数据'))

  const btn = findNodes(vm.root, (n) => n.tag === 'button').find((b) => collectText(b).trim() === '重试')
  assert.ok(btn, '应渲染「重试」按钮')
  assert.ok(String(btn.props.class ?? '').includes('retry-btn'))
  assert.equal(btn.props.link !== undefined && btn.props.link !== false, true)

  btn.props.onClick()
  assert.equal(vm.getRetries(), 1)
  vm.unmount()
})

test('TableEmpty：没有 error 时显示 text，不显示「重试」', () => {
  const vm = mountTableEmpty({ error: null, text: '还没有颜色' })
  assert.equal(collectText(vm.root).trim(), '还没有颜色')
  assert.equal(findNodes(vm.root, (n) => n.tag === 'button').length, 0)
  vm.unmount()
})
