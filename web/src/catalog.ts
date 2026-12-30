export function when(utc: string, zone: string, options: Intl.DateTimeFormatOptions = { dateStyle: 'medium', timeStyle: 'short' }) {
  return new Intl.DateTimeFormat('en-IN', { ...options, timeZone: zone }).format(new Date(utc))
}

export function price(paise: number) {
  return '₹' + (paise / 100).toLocaleString('en-IN', { minimumFractionDigits: paise % 100 ? 2 : 0 })
}

export const categories = {
  CONCERT: 'Concert', COMEDY: 'Comedy', SPORTS: 'Sports', COLLEGE_FEST: 'College fest',
  WORKSHOP: 'Workshop', THEATRE: 'Theatre',
} as const

export function category(value: string) {
  return categories[value as keyof typeof categories] ?? value
}

export function paise(value: string) {
  const [whole, fraction = ''] = value.split('.')
  const amount = Number(whole + fraction.padEnd(2, '0'))
  return /^[0-9]+([.][0-9]{1,2})?$/.test(value) && Number.isSafeInteger(amount) ? amount : null
}
