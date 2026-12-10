/**
 * 工艺单尺寸表公差和格子数值的解析、显示（docs/api/01-资料包.md §4.3，RFC 033 §4.2）。
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

export interface ParsedTol {
  tolPlus: number | null
  tolMinus: number | null
  /** 读不出来时保留原样（去首尾空白），标红、拦保存；读得出来是 null */
  bad: string | null
}

export interface ParsedSizeValue {
  empty: boolean
  value: number | '/' | null
  /** 读不出来或超范围时保留原样，标红、拦保存 */
  bad: string | null
}

/** 公差上限 99.99、最多两位小数（01 §3.17.1） */
function parseTolNum(text: string): number | null {
  if (!/^\d+(?:\.\d{1,2})?$/.test(text)) return null
  const n = Number(text)
  if (!Number.isFinite(n) || n < 0 || n > 99.99) return null
  return Math.round(n * 100) / 100
}

function formatCleanNum(n: number): string {
  return String(Math.round(n * 100) / 100)
}

/**
 * 解析公差输入框：
 * - 空 / 空白 → 两个 null
 * - `1`、`±1`、`+/-1`、`+-1` → 上下一样
 * - `+1/-0.5`、`-0.5/+1`、`+1 / −0.5`、`+1 -0.5`、`+1, -0.5` → 上下不一样
 * - `+1` → 只有往上（tolMinus = 0）；`-0.5` → 只有往下（tolPlus = 0）
 * - 其他、同号两项（如 `+1/+2`）、超 99.99 或超过两位小数 → bad
 */
export function parseTol(input: string | number | null | undefined): ParsedTol {
  if (input == null) return { tolPlus: null, tolMinus: null, bad: null }
  if (typeof input === 'number') {
    if (!Number.isFinite(input)) return { tolPlus: null, tolMinus: null, bad: String(input) }
    const abs = Math.abs(input)
    if (abs > 99.99) return { tolPlus: null, tolMinus: null, bad: String(input) }
    const rounded = Math.round(abs * 100) / 100
    if (Math.abs(abs - rounded) > 1e-9) return { tolPlus: null, tolMinus: null, bad: String(input) }
    return { tolPlus: rounded, tolMinus: rounded, bad: null }
  }

  const raw = input.trim()
  if (!raw) return { tolPlus: null, tolMinus: null, bad: null }

  const normalized = raw
    .normalize('NFKC')
    .replace(/[\u2212\u2013\u2014]/g, '-')
    .replace(/cm/gi, '')
    .replace(/\s+/g, ' ')
    .trim()

  if (!normalized) return { tolPlus: null, tolMinus: null, bad: raw }

  // 上下一样：1、±1、+-1、+/-1
  const sym = /^(?:±|\+\s*\/?\s*-)?\s*(\d+(?:\.\d+)?)$/.exec(normalized)
  if (sym) {
    const n = parseTolNum(sym[1]!)
    if (n != null) return { tolPlus: n, tolMinus: n, bad: null }
    return { tolPlus: null, tolMinus: null, bad: raw }
  }

  // 带正负号：+1、-0.5、+1/-0.5、-0.5/+1、+1 / -0.5、+1 -0.5、+1, -0.5
  const asym = /^([+-])\s*(\d+(?:\.\d+)?)(?:(?:\s*[/,，]\s*|\s+|(?=[+-]))([+-])\s*(\d+(?:\.\d+)?))?$/.exec(normalized)
  if (asym) {
    const sign1 = asym[1]!
    const n1 = parseTolNum(asym[2]!)
    if (n1 == null) return { tolPlus: null, tolMinus: null, bad: raw }
    if (asym[3]) {
      const sign2 = asym[3]
      const n2 = parseTolNum(asym[4]!)
      if (n2 == null || sign1 === sign2) return { tolPlus: null, tolMinus: null, bad: raw }
      return {
        tolPlus: sign1 === '+' ? n1 : n2,
        tolMinus: sign1 === '-' ? n1 : n2,
        bad: null,
      }
    }
    return {
      tolPlus: sign1 === '+' ? n1 : 0,
      tolMinus: sign1 === '-' ? n1 : 0,
      bad: null,
    }
  }

  return { tolPlus: null, tolMinus: null, bad: raw }
}

/** 显示公差：上下一样"±1"，上下不一样"+1 / −0.5"，读不出来原样显示，没写空串 */
export function fmtTol(
  tolPlus: number | null | undefined,
  tolMinus: number | null | undefined,
  bad?: string | null,
): string {
  if (bad) return bad
  if (tolPlus == null && tolMinus == null) return ''
  const p = tolPlus ?? 0
  const m = tolMinus ?? 0
  if (Math.round(p * 100) === Math.round(m * 100)) return `±${formatCleanNum(p)}`
  return `+${formatCleanNum(p)} / \u2212${formatCleanNum(m)}`
}

/**
 * 解析尺寸表单元格输入（01 §3.17.1、§4.3）：
 * - 空 → empty = true
 * - `/`、`／`、`-`、`—` → `'/'`（这个码没有这个部位）
 * - `0 < x < 1000` 且最多两位小数（允许末尾带 cm）→ number
 * - 其余（0、负数、>= 1000、超过两位小数、非数字）→ bad
 */
export function parseSizeValue(input: string): ParsedSizeValue {
  const raw = input.trim()
  if (!raw) return { empty: true, value: null, bad: null }
  const normalized = raw.normalize('NFKC').replace(/\s+/g, '')
  if (normalized === '/' || normalized === '-' || normalized === '\u2014' || normalized === '\u2212') {
    return { empty: false, value: '/', bad: null }
  }
  const numText = normalized.replace(/cm$/i, '')
  if (/^\d+(?:\.\d{1,2})?$/.test(numText)) {
    const n = Number(numText)
    if (Number.isFinite(n) && n > 0 && n < 1000) {
      return { empty: false, value: Math.round(n * 100) / 100, bad: null }
    }
  }
  return { empty: false, value: null, bad: raw }
}
