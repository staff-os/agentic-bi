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
    // 需要类型信息的规则。测试替身大量使用断言，只检查产品代码。
    files: ['src/**/*.{ts,tsx}'],
    ignores: ['src/**/*.test.{ts,tsx}'],
    languageOptions: {
      parserOptions: { projectService: true, tsconfigRootDir: import.meta.dirname },
    },
    rules: {
      '@typescript-eslint/no-floating-promises': 'error',
      // 事件属性传入 async 函数是 React 的常见写法，只检查其余位置。
      '@typescript-eslint/no-misused-promises': [
        'error',
        { checksVoidReturn: { attributes: false } },
      ],
      '@typescript-eslint/no-unsafe-assignment': 'error',
      // 存量断言按文件登记在 eslint-suppressions.json，只减不增。
      '@typescript-eslint/no-unsafe-type-assertion': 'error',
      // 有 default 分支即视为已处理其余取值。
      '@typescript-eslint/switch-exhaustiveness-check': [
        'error',
        { considerDefaultExhaustiveForUnions: true },
      ],
    },
  },
  {
    files: ['src/lib/api.ts', 'src/lib/**/*.test.ts'],
    rules: { 'no-restricted-globals': 'off' },
  },
)
