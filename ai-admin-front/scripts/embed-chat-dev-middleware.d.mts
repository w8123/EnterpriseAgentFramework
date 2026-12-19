import type { IncomingMessage, ServerResponse } from 'node:http'

export const documentDevMiddleware: typeof embedChatDevMiddleware
export function embedChatDevMiddleware(
  sdkDir: string,
): (request: IncomingMessage, response: ServerResponse, next: () => void) => void
