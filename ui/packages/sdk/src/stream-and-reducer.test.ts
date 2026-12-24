import { describe, expect, it, vi } from 'vitest'
import { AIUIProtocolError } from './errors'
import { applyUIMessageChunk, createUIMessageReducer } from './message-reducer'
import { readTextStream, readUIMessageSSEStream } from './stream'

function streamFromChunks(chunks: string[], onCancel?: () => void): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  let index = 0
  return new ReadableStream<Uint8Array>({
    pull(controller) {
      if (index < chunks.length) {
        controller.enqueue(encoder.encode(chunks[index++]!))
      } else {
        controller.close()
      }
    },
    cancel() {
      onCancel?.()
    },
  })
}

describe('SDK stream and reducer regressions', () => {
  it('throws AIUIProtocolError on malformed SSE JSON frames', async () => {
    const stream = streamFromChunks(['data: {not-valid-json}\n\n'])

    const consume = async () => {
      for await (const chunk of readUIMessageSSEStream(stream)) {
        void chunk
      }
    }

    await expect(consume()).rejects.toBeInstanceOf(AIUIProtocolError)
  })

  it('stops reading cleanly at [DONE] while skipping empty keep-alive frames', async () => {
    const onCancel = vi.fn()
    const stream = streamFromChunks(
      [
        'data:\n\n',
        'data: {"type":"text-delta","id":"t1","delta":"hello"}\n\n',
        'data: [DONE]\n\n',
        'data: {"type":"text-delta","id":"t1","delta":"ignored"}\n\n',
      ],
      onCancel,
    )

    const chunks = []
    for await (const chunk of readUIMessageSSEStream(stream)) {
      chunks.push(chunk)
    }

    expect(chunks).toEqual([{ type: 'text-delta', id: 't1', delta: 'hello' }])
    expect(onCancel).toHaveBeenCalledTimes(1)
  })

  it('cancels the underlying reader when exiting readTextStream early', async () => {
    const onCancel = vi.fn()
    const stream = streamFromChunks(['first', 'second', 'third'], onCancel)

    const received: string[] = []
    for await (const chunk of readTextStream(stream)) {
      received.push(chunk)
      break
    }

    expect(received).toEqual(['first'])
    expect(onCancel).toHaveBeenCalledTimes(1)
  })

  it('preserves finish-step terminal metadata when finish omits those fields', () => {
    const state = createUIMessageReducer({ messageId: 'msg-1' })

    applyUIMessageChunk(state, {
      type: 'finish-step',
      stepIndex: 0,
      finishReason: 'stop',
      rawFinishReason: 'end_turn',
      usage: { inputTokens: 10, outputTokens: 5, totalTokens: 15 },
    })
    applyUIMessageChunk(state, {
      type: 'finish',
    })

    expect(state.terminal).toEqual({
      finishReason: 'stop',
      rawFinishReason: 'end_turn',
      usage: { inputTokens: 10, outputTokens: 5, totalTokens: 15 },
    })
  })
})
