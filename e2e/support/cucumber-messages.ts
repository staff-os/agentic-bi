type CucumberMessage = { testCaseStarted?: unknown }

export const countStartedScenarios = (contents: string): number =>
  contents
    .split(/\r?\n/)
    .filter(Boolean)
    .map((line) => JSON.parse(line) as CucumberMessage)
    .filter((m) => m.testCaseStarted !== undefined).length

/** A tag selection that matches nothing must fail the run, not pass it. */
export const assertScenariosStarted = (contents: string): void => {
  if (countStartedScenarios(contents) === 0) {
    throw new Error('Cucumber selected zero scenarios. Check the tag expression and paths.')
  }
}
