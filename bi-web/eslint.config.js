import js from '@eslint/js'
import jsxA11y from 'eslint-plugin-jsx-a11y'
import reactHooks from 'eslint-plugin-react-hooks'
import globals from 'globals'
import tseslint from 'typescript-eslint'

export default tseslint.config(
  { ignores: ['dist', 'coverage'] },
  {
    extends: [js.configs.recommended, ...tseslint.configs.strict, jsxA11y.flatConfigs.recommended],
    files: ['**/*.{ts,tsx}'],
    languageOptions: { ecmaVersion: 2022, globals: globals.browser },
    plugins: { 'react-hooks': reactHooks },
    rules: {
      ...reactHooks.configs.recommended.rules,
      'no-console': 'error',
      // Components talk to the API only through src/lib/api.ts.
      'no-restricted-globals': ['error', { name: 'fetch', message: 'Use src/lib/api.ts' }],
    },
  },
  {
    files: ['src/lib/api.ts', 'src/lib/**/*.test.ts'],
    rules: { 'no-restricted-globals': 'off' },
  },
)
