import axios, { AxiosHeaders } from 'axios'
import { ElMessage } from 'element-plus'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { controlRequest, isCanceledRequestError, type ApiBusinessError } from '@/api/request'

describe('request interceptors: cancellation and business envelope errors', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('unwraps only successful 200 envelopes, preserving bare DTOs and rejecting code zero', async () => {
    const read = (data: unknown) => controlRequest.get('/api/test-envelope', {
      errorFeedback: 'local',
      adapter: async config => ({ data, status: 200, statusText: 'OK', headers: new AxiosHeaders(), config }),
    })
    const dto = { version: 2 }
    expect((await read(dto)).data).toEqual(dto)
    expect((await read({ code: 200, data: dto })).data).toEqual(dto)
    await expect(read({ code: 0, data: dto })).rejects.toMatchObject({ code: 0 })
  })

  it('recognizes axios CanceledError, ERR_CANCELED, and DOM AbortError without triggering ElMessage.error', async () => {
    const toastSpy = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)

    expect(isCanceledRequestError(new axios.CanceledError('aborted'))).toBe(true)
    expect(isCanceledRequestError({ code: 'ERR_CANCELED', message: 'canceled' })).toBe(true)
    expect(isCanceledRequestError({ name: 'CanceledError', message: 'canceled' })).toBe(true)
    expect(isCanceledRequestError(new DOMException('The operation was aborted.', 'AbortError'))).toBe(true)
    expect(isCanceledRequestError(new Error('ordinary failure'))).toBe(false)

    const controller = new AbortController()
    controller.abort()

    await expect(
      controlRequest.get('/api/test-cancel', {
        signal: controller.signal,
        adapter: async (config) => {
          throw new axios.CanceledError('canceled', config)
        },
      }),
    ).rejects.toMatchObject({ code: 'ERR_CANCELED' })

    await expect(
      controlRequest.get('/api/test-dom-abort', {
        adapter: async () => {
          throw new DOMException('The operation was aborted.', 'AbortError')
        },
      }),
    ).rejects.toMatchObject({ name: 'AbortError' })

    expect(toastSpy).not.toHaveBeenCalled()
  })

  it('preserves code, httpStatus, traceId, and compatible status/response for HTTP 200 4xx/5xx envelopes', async () => {
    const toastSpy = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    const payload = { code: 403, message: '当前账号无权查看该资源', traceId: 'trace-403' }

    let caught: unknown
    try {
      await controlRequest.get('/api/test-forbidden', {
        adapter: async (config) => ({
          data: payload,
          status: 200,
          statusText: 'OK',
          headers: new AxiosHeaders(),
          config,
        }),
      })
    } catch (err) {
      caught = err
    }

    expect(caught).toBeInstanceOf(Error)
    const bizErr = caught as ApiBusinessError
    expect(bizErr.message).toBe('当前账号无权查看该资源')
    expect(bizErr.code).toBe(403)
    expect(bizErr.httpStatus).toBe(200)
    expect(bizErr.traceId).toBe('trace-403')
    expect(bizErr.status).toBe(403)
    expect(bizErr.response).toMatchObject({
      status: 403,
      data: payload,
    })
    expect(toastSpy).toHaveBeenCalledWith('当前账号无权查看该资源')
  })

  it('suppresses toast when errorFeedback=local and avoids fabricating HTTP status for non-HTTP business codes', async () => {
    const toastSpy = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    const payload = { code: 1001, message: '参数业务规则校验未通过' }

    let caught: unknown
    try {
      await controlRequest.post('/api/test-biz-code', {}, {
        errorFeedback: 'local',
        adapter: async (config) => ({
          data: payload,
          status: 200,
          statusText: 'OK',
          headers: new AxiosHeaders(),
          config,
        }),
      })
    } catch (err) {
      caught = err
    }

    expect(caught).toBeInstanceOf(Error)
    const bizErr = caught as ApiBusinessError
    expect(bizErr.message).toBe('参数业务规则校验未通过')
    expect(bizErr.code).toBe(1001)
    expect(bizErr.httpStatus).toBe(200)
    expect(bizErr.status).toBeUndefined()
    expect(bizErr.response).toBeUndefined()
    expect(toastSpy).not.toHaveBeenCalled()
  })
})
