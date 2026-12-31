import type { OnboardingModuleCard, OnboardingPageSummary } from '@/api/projectOnboardingCheckpoint'

export function isPageLit(mod: OnboardingModuleCard, page: OnboardingPageSummary): boolean {
  return page.status === 'DONE' || page.status === 'OPENED' || mod.status === 'DONE' || mod.status === 'OPENED'
}
