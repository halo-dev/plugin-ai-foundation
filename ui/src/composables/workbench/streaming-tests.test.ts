import { ModelOptionModelTypeEnum, type ModelOption } from '@/api/generated'
import { useLanguageGenerationSettings } from '@/composables/workbench/use-language-generation-settings'
import {
  EXAMPLE_PROMPTS,
  createAssistantUIMessage,
  createUserUIMessage,
  type WorkbenchMessage,
} from '@/utils/model-test-workbench'
import { useChat } from '@halo-dev/ai-foundation-sdk'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { computed, createApp, ref, shallowRef, type App } from 'vue'
import { useChatWorkbench } from './use-chat-workbench'
import { useRagTest } from './use-rag-test'

vi.mock('@halo-dev/ai-foundation-sdk', () => ({
  DefaultChatTransport: class {
    constructor(_options: unknown) {}
  },
  lastAssistantMessageHasCompletedToolContinuations: vi.fn(),
  useChat: vi.fn(),
}))

interface MockChat {
  messages: ReturnType<typeof shallowRef<unknown[]>>
  error: ReturnType<typeof shallowRef<Error | undefined>>
  setMessages: ReturnType<typeof vi.fn>
  sendMessage: ReturnType<typeof vi.fn>
  regenerate: ReturnType<typeof vi.fn>
  addToolOutput: ReturnType<typeof vi.fn>
  addToolApprovalResponse: ReturnType<typeof vi.fn>
  stop: ReturnType<typeof vi.fn>
}

const apps: App[] = []
const chatInstances: MockChat[] = []

beforeEach(() => {
  vi.clearAllMocks()
  chatInstances.length = 0
  vi.mocked(useChat).mockImplementation(() => {
    const chat = createMockChat()
    chatInstances.push(chat)
    return chat as never
  })
})

afterEach(() => {
  apps.splice(0).forEach((app) => app.unmount())
})

describe('useChatWorkbench', () => {
  it('completes an assistant message and maps the request parameters', async () => {
    const { result: chat } = withSetup(() => createChatWorkbench())
    chat.input.value = ' Hello '

    await chat.sendMessage()

    expect(chat.messages.value).toHaveLength(2)
    expect(chat.messages.value[0]).toMatchObject({ role: 'user', content: 'Hello' })
    expect(chat.messages.value[1]).toMatchObject({
      role: 'assistant',
      modelName: 'language-model',
      state: 'done',
    })
    expect(chat.isStreaming.value).toBe(false)
    expect(chatInstances[0].sendMessage).toHaveBeenCalledWith(undefined, {
      body: expect.objectContaining({
        temperature: 0.7,
        topP: 1,
        maxOutputTokens: 4096,
        maxRetries: 2,
      }),
    })
  })

  it('marks an assistant message as failed when streaming rejects', async () => {
    const { result: chat } = withSetup(() => createChatWorkbench())
    chatInstances[0].sendMessage.mockRejectedValue(new Error('network down'))

    await chat.sendMessage('Hello')

    expect(chat.messages.value[1]).toMatchObject({
      role: 'assistant',
      content: '请求失败: network down',
      state: 'error',
    })
    expect(chat.isStreaming.value).toBe(false)
  })

  it('stops an active stream and preserves the stopped state after abort', async () => {
    const pending = deferred<void>()
    const { result: chat } = withSetup(() => createChatWorkbench())
    chatInstances[0].sendMessage.mockReturnValue(pending.promise)

    const sending = chat.sendMessage('Hello')
    expect(chat.isStreaming.value).toBe(true)

    chat.stopGeneration()
    pending.reject(abortError())
    await sending

    expect(chatInstances[0].stop).toHaveBeenCalled()
    expect(chat.messages.value[1]).toMatchObject({ state: 'stopped' })
    expect(chat.isStreaming.value).toBe(false)
  })

  it('does not let a stopped request clear the state of a newer request', async () => {
    const first = deferred<void>()
    const second = deferred<void>()
    const { result: chat } = withSetup(() => createChatWorkbench())
    chatInstances[0].sendMessage
      .mockReturnValueOnce(first.promise)
      .mockReturnValueOnce(second.promise)

    const sendingFirst = chat.sendMessage('First')
    chat.stopGeneration()
    const sendingSecond = chat.sendMessage('Second')

    first.reject(new Error('stale failure'))
    await sendingFirst

    expect(chat.isStreaming.value).toBe(true)
    expect(chat.messages.value[1]).toMatchObject({ state: 'stopped' })
    expect(chat.messages.value[3]).toMatchObject({ state: 'streaming' })

    second.resolve()
    await sendingSecond

    expect(chat.isStreaming.value).toBe(false)
    expect(chat.messages.value[3]).toMatchObject({ state: 'done' })
  })

  it('submits an external tool result only once while the continuation is pending', async () => {
    const pending = deferred<void>()
    const { result: chat } = withSetup(() => createChatWorkbench())
    chatInstances[0].addToolOutput.mockReturnValue(pending.promise)
    const target: WorkbenchMessage = {
      id: 'assistant-1',
      role: 'assistant',
      content: '',
      state: 'done',
      toolEvents: [
        {
          id: 'event-1',
          type: 'tool-call',
          summary: 'external tool',
          toolCallId: 'call-1',
          toolName: 'external_tool',
          externalStatus: 'pending',
        },
      ],
    }
    chat.messages.value = [target]

    const first = chat.handleExternalToolResult({
      messageId: target.id,
      eventId: 'event-1',
      resultText: '{"ok":true}',
    })
    const second = chat.handleExternalToolResult({
      messageId: target.id,
      eventId: 'event-1',
      resultText: '{"ok":true}',
    })

    expect(chat.externalToolSubmittingKeys.value).toEqual(['assistant-1:event-1'])
    expect(chatInstances[0].addToolOutput).toHaveBeenCalledTimes(1)

    pending.resolve()
    await Promise.all([first, second])

    expect(chat.externalToolSubmittingKeys.value).toEqual([])
    expect(chatInstances[0].addToolOutput).toHaveBeenCalledTimes(1)
    expect(chatInstances[0].addToolOutput).toHaveBeenCalledWith(
      { toolCallId: 'call-1', output: { ok: true } },
      { body: expect.objectContaining({ temperature: 0.7 }) },
    )
    expect(chatInstances[0].sendMessage).not.toHaveBeenCalled()
    expect(target.state).toBe('done')
  })

  it('truncates local history when regenerating a middle assistant message', async () => {
    const { result: chat } = withSetup(() => createChatWorkbench())
    const firstUser: WorkbenchMessage = {
      id: 'user-1',
      role: 'user',
      content: 'First',
      uiMessage: createUserUIMessage('ui-user-1', 'First'),
    }
    const target: WorkbenchMessage = {
      id: 'assistant-1',
      role: 'assistant',
      content: 'Old answer',
      state: 'done',
      uiMessage: {
        id: 'ui-assistant-1',
        role: 'ASSISTANT',
        parts: [{ type: 'text', id: 'answer-1', text: 'Old answer' }],
      },
    }
    const laterUser: WorkbenchMessage = {
      id: 'user-2',
      role: 'user',
      content: 'Later',
      uiMessage: createUserUIMessage('ui-user-2', 'Later'),
    }
    const laterAssistant: WorkbenchMessage = {
      id: 'assistant-2',
      role: 'assistant',
      content: 'Later answer',
      state: 'done',
      uiMessage: createAssistantUIMessage('ui-assistant-2'),
    }
    chat.messages.value = [firstUser, target, laterUser, laterAssistant]

    await chat.regenerate(1)

    expect(chat.messages.value.map((message) => message.id)).toEqual([
      'user-1',
      'assistant-1',
    ])
    expect(chatInstances[0].regenerate).toHaveBeenCalledWith({
      messageId: 'ui-assistant-1',
      body: expect.objectContaining({ temperature: 0.7 }),
    })
    expect(chatInstances[0].setMessages).toHaveBeenLastCalledWith([
      expect.objectContaining({ id: 'ui-user-1' }),
      expect.objectContaining({ id: 'ui-assistant-1' }),
    ])
  })

  it('blocks sending while a tool approval or external tool result is pending', async () => {
    const { result: chat } = withSetup(() => createChatWorkbench())
    chat.messages.value = [
      {
        id: 'assistant-1',
        role: 'assistant',
        content: '',
        state: 'done',
        toolEvents: [
          {
            id: 'approval-event',
            type: 'tool-approval-request',
            approvalId: 'approval-1',
            approvalStatus: 'pending',
            summary: 'approval',
          },
        ],
      },
    ]

    expect(chat.hasPendingToolInteraction.value).toBe(true)

    chat.input.value = 'New message'
    await chat.sendMessage()

    expect(chat.messages.value).toHaveLength(1)
    expect(chatInstances[0].sendMessage).not.toHaveBeenCalled()
  })

  it('resumes an approved tool message with a new request id and stops it', async () => {
    const pending = deferred<void>()
    const { result: chat } = withSetup(() => createChatWorkbench())
    chatInstances[0].addToolApprovalResponse.mockReturnValue(pending.promise)
    const target: WorkbenchMessage = {
      id: 'assistant-1',
      role: 'assistant',
      content: 'approval needed',
      state: 'done',
      requestId: 'request-1',
      toolEvents: [
        {
          id: 'event-1',
          type: 'tool-approval-request',
          approvalId: 'approval-1',
          approvalStatus: 'pending',
          summary: 'approval',
        },
      ],
    }
    chat.messages.value = [target]

    const approving = chat.handleToolApproval({
      messageId: target.id,
      eventId: 'event-1',
      approved: true,
    })

    expect(target.state).toBe('streaming')
    expect(target.requestId).not.toBe('request-1')

    chat.stopGeneration()
    pending.resolve()
    await approving

    expect(target.state).toBe('stopped')
    expect(chat.isStreaming.value).toBe(false)
  })

  it('configures the dedicated tool input stream test from its example prompt', () => {
    const settings = useLanguageGenerationSettings()
    const { result: chat } = withSetup(() =>
      useChatWorkbench({
        selectedModel: computed(() => languageModel),
        activeModels: computed(() => [languageModel]),
        testMode: ref('chat'),
        settings,
      }),
    )
    const prompt = EXAMPLE_PROMPTS.find((item) => item.id === 'tool-input-stream-test')
    expect(prompt).toBeDefined()

    chat.applyExamplePrompt(prompt!)

    expect(chat.input.value).toContain('halo_tool_input_stream_test')
    expect(settings.toolInputStreamTestEnabled.value).toBe(true)
    expect(settings.testToolEnabled.value).toBe(false)
    expect(settings.agentTestToolsEnabled.value).toBe(false)
  })
})

describe('useRagTest', () => {
  it('completes a RAG response and maps query, sources, and generation settings', async () => {
    const { result: rag } = withSetup(() => {
      const settings = useLanguageGenerationSettings()
      settings.chatHeadersText.value = '{"X-Trace":"trace-1"}'
      return useRagTest({
        selectedModel: computed(() => languageModel),
        settings,
      })
    })

    await rag.runRagTest()

    expect(rag.ragMessages.value).toHaveLength(2)
    expect(rag.ragMessages.value[1]).toMatchObject({
      role: 'assistant',
      modelName: 'language-model',
      state: 'done',
    })
    expect(rag.isRagTesting.value).toBe(false)
    expect(chatInstances[0].sendMessage).toHaveBeenCalledWith(undefined, {
      body: expect.objectContaining({
        query: 'AI Foundation 如何支持 RAG?',
        topN: 4,
        temperature: 0.7,
        maxOutputTokens: 4096,
        headers: { 'X-Trace': 'trace-1' },
        sources: expect.arrayContaining([
          expect.objectContaining({ id: 'source-1', title: 'AI Foundation' }),
        ]),
      }),
    })
  })

  it('marks the RAG assistant message as stopped after an abort', async () => {
    const { result: rag } = withSetup(() =>
      useRagTest({
        selectedModel: computed(() => languageModel),
        settings: useLanguageGenerationSettings(),
      }),
    )
    chatInstances[0].sendMessage.mockRejectedValue(abortError())

    await rag.runRagTest()

    expect(rag.ragMessages.value[1]).toMatchObject({ state: 'stopped' })
    expect(rag.ragError.value).toBe('')
    expect(rag.isRagTesting.value).toBe(false)
  })

  it('marks the RAG message as stopped immediately and keeps it stopped when the stream resolves', async () => {
    const pending = deferred<void>()
    const { result: rag } = withSetup(() =>
      useRagTest({
        selectedModel: computed(() => languageModel),
        settings: useLanguageGenerationSettings(),
      }),
    )
    chatInstances[0].sendMessage.mockReturnValue(pending.promise)

    const running = rag.runRagTest()
    expect(rag.ragMessages.value[1]).toMatchObject({ state: 'streaming' })

    rag.stopRagTest()
    expect(rag.ragMessages.value[1]).toMatchObject({ state: 'stopped' })
    expect(rag.isRagTesting.value).toBe(false)

    pending.resolve()
    await running

    expect(rag.ragMessages.value[1]).toMatchObject({ state: 'stopped' })
  })

  it('surfaces RAG streaming failures and clears the loading state', async () => {
    const { result: rag } = withSetup(() =>
      useRagTest({
        selectedModel: computed(() => languageModel),
        settings: useLanguageGenerationSettings(),
      }),
    )
    chatInstances[0].sendMessage.mockRejectedValue(new Error('network down'))

    await rag.runRagTest()

    expect(rag.ragError.value).toBe('请求失败: network down')
    expect(rag.ragMessages.value[1]).toMatchObject({
      content: '请求失败: network down',
      state: 'error',
    })
    expect(rag.isRagTesting.value).toBe(false)
  })
})

function createChatWorkbench() {
  return useChatWorkbench({
    selectedModel: computed(() => languageModel),
    activeModels: computed(() => [languageModel]),
    testMode: ref('chat'),
    settings: useLanguageGenerationSettings(),
  })
}

function createMockChat(): MockChat {
  const messages = shallowRef<unknown[]>([])
  return {
    messages,
    error: shallowRef<Error>(),
    setMessages: vi.fn((next: unknown[]) => {
      messages.value = [...next]
    }),
    sendMessage: vi.fn().mockResolvedValue(undefined),
    regenerate: vi.fn().mockResolvedValue(undefined),
    addToolOutput: vi.fn().mockResolvedValue(undefined),
    addToolApprovalResponse: vi.fn().mockResolvedValue(undefined),
    stop: vi.fn(),
  }
}

function withSetup<T>(factory: () => T) {
  let result!: T
  const app = createApp({
    setup() {
      result = factory()
      return () => null
    },
  })
  app.mount(document.createElement('div'))
  apps.push(app)
  return { result }
}

function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise
    reject = rejectPromise
  })
  return { promise, resolve, reject }
}

function abortError() {
  const error = new Error('aborted')
  error.name = 'AbortError'
  return error
}

const languageModel: ModelOption = {
  name: 'language-model',
  modelId: 'provider-model-id',
  displayName: 'Language Model',
  modelType: ModelOptionModelTypeEnum.Language,
}
