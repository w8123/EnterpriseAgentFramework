import claudeCodeIcon from '@/assets/ai-coding-providers/claude-code.svg'
import codexIcon from '@/assets/ai-coding-providers/codex.svg'
import cursorIcon from '@/assets/ai-coding-providers/cursor.svg'
import traeIcon from '@/assets/ai-coding-providers/trae.svg'
import type { AiCodingExecutorProvider } from '@/types/aiCodingTask'

export const aiCodingProviderIcons: Readonly<Record<AiCodingExecutorProvider, string | undefined>> = {
  CLAUDE_CODE: claudeCodeIcon,
  CODEX: codexIcon,
  CURSOR: cursorIcon,
  TRAE: traeIcon,
  OTHER: undefined,
}
