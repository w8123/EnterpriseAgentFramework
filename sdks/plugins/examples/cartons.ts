// DSH tool using the tools-only registration contract. No live service or credentials.
import type { Context } from '@deepseek-ai/cordis'
import { defineTool } from '@deepseek-ai/dsh-tools'

export const name = 'carton-counter'
export const inject = ['tools']

export function apply(ctx: Context) {
  ctx.tools.register(defineTool({
    name: 'cartons',
    description: '按整箱数量、每箱件数和散件数量计算库存件数。',
    parameters: {
      boxes: { type: 'number', required: true },
      units: { type: 'number', required: true },
      loose: { type: 'number', required: true },
    },
    output: { schema: { type: 'number' } },
    async execute(args) {
      return args.boxes * args.units + args.loose
    },
  }))
}
