type State =
  | 'root'
  | 'done'
  | 'string'
  | 'escape'
  | 'unicode'
  | 'literal'
  | 'number'
  | 'object-start'
  | 'object-key'
  | 'key-escape'
  | 'key-unicode'
  | 'object-after-key'
  | 'object-before-value'
  | 'object-after-value'
  | 'object-after-comma'
  | 'array-start'
  | 'array-after-value'
  | 'array-after-comma'

type NumberPhase = 'sign' | 'zero' | 'int' | 'dot' | 'frac' | 'exp' | 'exp-sign' | 'exp-digits'

const JSON_LITERALS = ['true', 'false', 'null'] as const

/** Repairs a syntactically incomplete JSON prefix without accepting otherwise invalid JSON. */
export function fixJson(input: string): string {
  const stack: State[] = ['root']
  let lastValidIndex = -1
  let literalStart = -1
  let unicodeDigits = 0
  let numberPhase: NumberPhase = 'sign'

  const beginValue = (character: string, index: number, after: State): boolean => {
    if (character === '"') {
      lastValidIndex = index
      stack.pop()
      stack.push(after, 'string')
      return true
    }
    if ('ftn'.includes(character)) {
      lastValidIndex = index
      literalStart = index
      stack.pop()
      stack.push(after, 'literal')
      return true
    }
    if (character === '-') {
      numberPhase = 'sign'
      stack.pop()
      stack.push(after, 'number')
      return true
    }
    if (isDigit(character)) {
      numberPhase = character === '0' ? 'zero' : 'int'
      lastValidIndex = index
      stack.pop()
      stack.push(after, 'number')
      return true
    }
    if (character === '{') {
      lastValidIndex = index
      stack.pop()
      stack.push(after, 'object-start')
      return true
    }
    if (character === '[') {
      lastValidIndex = index
      stack.pop()
      stack.push(after, 'array-start')
      return true
    }
    return false
  }

  const handleAfterValue = (character: string, index: number): boolean => {
    const parent = stack[stack.length - 1]
    if (isWhitespace(character)) {
      return true
    }
    if (parent === 'object-after-value') {
      if (character === ',') {
        stack.pop()
        stack.push('object-after-comma')
        return true
      }
      if (character === '}') {
        lastValidIndex = index
        stack.pop()
        return true
      }
      return false
    }
    if (parent === 'array-after-value') {
      if (character === ',') {
        stack.pop()
        stack.push('array-after-comma')
        return true
      }
      if (character === ']') {
        lastValidIndex = index
        stack.pop()
        return true
      }
      return false
    }
    return false
  }

  const isValueDelimiter = (character: string): boolean =>
    isWhitespace(character) || character === ',' || character === '}' || character === ']'

  for (let index = 0; index < input.length; index++) {
    const character = input[index]!
    const state = stack[stack.length - 1]
    switch (state) {
      case 'root':
        if (isWhitespace(character)) break
        if (!beginValue(character, index, 'done')) return input
        break
      case 'done':
        if (!isWhitespace(character)) return input
        break
      case 'object-start':
      case 'object-after-comma':
        if (isWhitespace(character)) break
        if (character === '"') {
          stack.pop()
          stack.push('object-key')
        } else if (state === 'object-start' && character === '}') {
          lastValidIndex = index
          stack.pop()
        } else {
          return input
        }
        break
      case 'object-key':
        if (character === '"') {
          stack.pop()
          stack.push('object-after-key')
        } else if (character === '\\') {
          stack.push('key-escape')
        }
        break
      case 'key-escape':
        stack.pop()
        if (character === 'u') {
          unicodeDigits = 0
          stack.push('key-unicode')
        }
        break
      case 'key-unicode':
        if (!isHexDigit(character)) return input
        if (++unicodeDigits === 4) {
          stack.pop()
        }
        break
      case 'object-after-key':
        if (isWhitespace(character)) break
        if (character === ':') {
          stack.pop()
          stack.push('object-before-value')
        } else {
          return input
        }
        break
      case 'object-before-value':
        if (isWhitespace(character)) break
        if (!beginValue(character, index, 'object-after-value')) return input
        break
      case 'object-after-value':
        if (!handleAfterValue(character, index)) return input
        break
      case 'array-start':
        if (isWhitespace(character)) break
        if (character === ']') {
          lastValidIndex = index
          stack.pop()
        } else if (!beginValue(character, index, 'array-after-value')) {
          return input
        }
        break
      case 'array-after-value':
        if (!handleAfterValue(character, index)) return input
        break
      case 'array-after-comma':
        if (isWhitespace(character)) break
        if (!beginValue(character, index, 'array-after-value')) return input
        break
      case 'string':
        if (character === '"') {
          stack.pop()
          lastValidIndex = index
        } else if (character === '\\') {
          stack.push('escape')
        } else {
          lastValidIndex = index
        }
        break
      case 'escape':
        stack.pop()
        if (character === 'u') {
          unicodeDigits = 0
          stack.push('unicode')
        } else {
          lastValidIndex = index
        }
        break
      case 'unicode':
        if (!isHexDigit(character)) return input
        if (++unicodeDigits === 4) {
          stack.pop()
          lastValidIndex = index
        }
        break
      case 'number':
        if (numberPhase === 'sign') {
          if (isDigit(character)) {
            numberPhase = character === '0' ? 'zero' : 'int'
            lastValidIndex = index
          } else {
            return input
          }
        } else if (numberPhase === 'zero') {
          if (character === '.') {
            numberPhase = 'dot'
          } else if (character === 'e' || character === 'E') {
            numberPhase = 'exp'
          } else if (isValueDelimiter(character)) {
            stack.pop()
            if (!handleAfterValue(character, index)) return input
          } else {
            return input
          }
        } else if (numberPhase === 'int') {
          if (isDigit(character)) {
            lastValidIndex = index
          } else if (character === '.') {
            numberPhase = 'dot'
          } else if (character === 'e' || character === 'E') {
            numberPhase = 'exp'
          } else if (isValueDelimiter(character)) {
            stack.pop()
            if (!handleAfterValue(character, index)) return input
          } else {
            return input
          }
        } else if (numberPhase === 'dot') {
          if (isDigit(character)) {
            numberPhase = 'frac'
            lastValidIndex = index
          } else {
            return input
          }
        } else if (numberPhase === 'frac') {
          if (isDigit(character)) {
            lastValidIndex = index
          } else if (character === 'e' || character === 'E') {
            numberPhase = 'exp'
          } else if (isValueDelimiter(character)) {
            stack.pop()
            if (!handleAfterValue(character, index)) return input
          } else {
            return input
          }
        } else if (numberPhase === 'exp') {
          if (character === '+' || character === '-') {
            numberPhase = 'exp-sign'
          } else if (isDigit(character)) {
            numberPhase = 'exp-digits'
            lastValidIndex = index
          } else {
            return input
          }
        } else if (numberPhase === 'exp-sign') {
          if (isDigit(character)) {
            numberPhase = 'exp-digits'
            lastValidIndex = index
          } else {
            return input
          }
        } else {
          if (isDigit(character)) {
            lastValidIndex = index
          } else if (isValueDelimiter(character)) {
            stack.pop()
            if (!handleAfterValue(character, index)) return input
          } else {
            return input
          }
        }
        break
      case 'literal': {
        const fragment = input.slice(literalStart, index + 1)
        if (JSON_LITERALS.some((value) => value.startsWith(fragment))) {
          lastValidIndex = index
        } else {
          const previous = input.slice(literalStart, index)
          if (!JSON_LITERALS.includes(previous as (typeof JSON_LITERALS)[number])) {
            return input
          }
          stack.pop()
          if (!handleAfterValue(character, index)) return input
        }
        break
      }
    }
  }

  let result = input.slice(0, lastValidIndex + 1)
  for (let index = stack.length - 1; index >= 0; index--) {
    result += completionForState(stack[index], input, literalStart)
  }
  return result
}

/** Parses complete or repairable partial JSON, returning undefined until parsing is possible. */
export function parsePartialJson(input: string | undefined): unknown | undefined {
  if (input === undefined || input.trim() === '') return undefined

  const parsed = tryParseJson(input)
  if (parsed !== undefined) {
    return parsed
  }
  return tryParseJson(fixJson(input))
}

function completionForState(state: State | undefined, input: string, literalStart: number): string {
  if (state === 'string') {
    return '"'
  }
  if (state?.startsWith('object-')) {
    return '}'
  }
  if (state?.startsWith('array-')) {
    return ']'
  }
  if (state !== 'literal') {
    return ''
  }

  const fragment = input.slice(literalStart)
  const literal = JSON_LITERALS.find((value) => value.startsWith(fragment))
  return literal?.slice(fragment.length) ?? ''
}

function tryParseJson(input: string): unknown | undefined {
  try {
    return JSON.parse(input)
  } catch {
    return undefined
  }
}

function isDigit(character: string): boolean {
  return character >= '0' && character <= '9'
}

function isHexDigit(character: string): boolean {
  return /^[0-9a-f]$/i.test(character)
}

function isWhitespace(character: string): boolean {
  return character === ' ' || character === '\n' || character === '\r' || character === '\t'
}
