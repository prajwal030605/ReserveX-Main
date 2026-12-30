// Enabled only by the static build in scripts/vercel.mjs.
export const portfolio = import.meta.env.MODE === 'portfolio'
export const wakeMessage = 'The demo server may be waking up. Wait about a minute, then try again.'
