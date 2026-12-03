import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { problemFixtures } from '../msw/fixtures';

describe('review — контрактная и gate регрессия', () => {
  it('каждый ProblemDetail.title совпадает со стабильным code', () => {
    for (const problem of Object.values(problemFixtures)) {
      expect(problem.title, problem.code).toBe(problem.code);
    }
  });

  it('Lighthouse runner вызывает обязательную screen-specific readiness проверку', () => {
    const source = readFileSync('scripts/lighthouse.mjs', 'utf8');
    expect(source).toContain('assertScreenReadiness');
    expect(source).toContain('populatedSearch');
    expect(source).toContain('openDialog');
    expect(source).toContain('operationBars');
  });
});
