import type { MarketBinding } from '@/types/httpApiMarket'

export function marketBinding(value: unknown): MarketBinding {
  const pin = value as MarketBinding
  const positive = (n: number) => Number.isSafeInteger(n) && n > 0
  if (!positive(pin?.connectionId) || !positive(pin.connectionRevision) || !positive(pin.operationId)
    || typeof pin.sourceRevision !== 'string' || !/^[a-f0-9]{64}$/.test(pin.sourceRevision)) {
    throw new Error('市场连接或来源版本无效，请重新选择。')
  }
  const { connectionId, connectionRevision, operationId, sourceRevision } = pin
  return { connectionId, connectionRevision, operationId, sourceRevision }
}
export function readMarketTools(raw: unknown): MarketBinding[] {
  if (raw === undefined) return []
  if (!Array.isArray(raw)) throw new Error('市场 API 工具列表格式错误，请核对配置。')
  if (raw.length > 16) throw new Error('每个 Agent 最多绑定 16 个市场连接。')
  const bindings = raw.map(marketBinding)
  if (new Set(bindings.map(item => item.connectionId)).size !== bindings.length) throw new Error('请勿重复绑定同一市场连接。')
  return bindings
}
export function sameBinding(left: MarketBinding, right: MarketBinding) {
  return left.connectionId === right.connectionId && left.connectionRevision === right.connectionRevision
    && left.operationId === right.operationId && left.sourceRevision === right.sourceRevision
}
