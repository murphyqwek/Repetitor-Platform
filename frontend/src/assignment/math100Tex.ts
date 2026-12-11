export function normalizeMath100Tex(formula: string) {
  // Math100 repeats an array's column specification using LaTeX's array-package syntax.
  return formula.replace(/(\\begin\{array\}\s*\{)\*\s*\{([1-9]\d?)\}\s*\{([lcr|]+)\}/g,
    (_, array: string, count: string, columns: string) => array + columns.repeat(Number(count)));
}
