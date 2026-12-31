import type { SdkAccessLanguage } from '../composables/useSdkAccessWizardUiState'

// These fragments extend an already configured host. They never run in the console.
export const sdkMethodExamples: Record<SdkAccessLanguage, string> = {
  csharp: `builder.Services.AddReachAI(builder.Configuration.GetSection("ReachAI"))
    .AddCapabilitiesFrom<YourBusinessCapabilities>();`,
  python: `from pydantic import BaseModel

class Order(BaseModel):
    order_id: str
    status: str

@reach.capability(name="order.query", side_effect="READ", business_identity_required=True)
async def query_order(order_id: str) -> Order:
    raise NotImplementedError("请调用已授权的业务方法")

reach.mount(app)`,
  node: `const { currentInvocation } = require('@reachai/node-sdk')
reach.capability({
  name: 'order.query', title: '查询订单', sideEffect: 'READ', businessIdentityRequired: true,
  inputSchema: { type: 'object', properties: { orderId: { type: 'string' } }, required: ['orderId'] },
  outputSchema: { type: 'object', properties: { id: { type: 'string' }, status: { type: 'string' } }, required: ['id', 'status'] },
  handler: async ({ orderId }) => {
    const identity = currentInvocation()
    // 结合 identity 与业务库的订单所有权进行授权。
    throw new Error('请调用已授权的业务服务')
  },
})`,
  go: `err = sdk.RegisterCapability(reachai.Capability{
  Name: "order.query", Title: "查询订单", SideEffect: "READ", BusinessIdentityRequired: true,
  InputSchema: map[string]any{"type":"object", "properties":map[string]any{"orderId":map[string]any{"type":"string"}}, "required":[]string{"orderId"}},
  OutputSchema: map[string]any{"type":"object", "properties":map[string]any{"id":map[string]any{"type":"string"}}, "required":[]string{"id"}},
  Handler: func(ctx context.Context, args map[string]any) (any, error) {
    return nil, errors.New("请调用已授权的业务服务")
  },
})
if err != nil { log.Fatal("invalid capability declaration") }`,
  php: `$reach->capability('order.query', function (string $orderId): array {
    throw new \\LogicException('请调用已授权的业务方法');
}, [
    'title' => '查询订单', 'sideEffect' => 'READ', 'businessIdentityRequired' => true,
    'parameters' => ['orderId' => ['type' => 'string', 'description' => '订单号']],
    'returns' => ['type' => 'object', 'properties' => [
        'orderId' => ['type' => 'string', 'required' => true],
        'status' => ['type' => 'string', 'required' => true],
    ]],
]);`,
  java: `@ReachCapability(
    name = "order.query", title = "查询订单",
    description = "查询当前用户有权查看的订单",
    sideEffect = ReachSideEffectLevel.READ,
    businessIdentityRequired = true)
public OrderView query(@ReachParam(name = "orderId", required = true) String orderId) {
    return orderService.findVisibleOrder(orderId);
}`,
}
