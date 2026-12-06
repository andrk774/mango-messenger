import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import 'sonner/dist/styles.css'
import './styles.css'
// Radix's react-style-singleton reads this nonce for its scroll-lock stylesheet.
Object.assign(window, { __webpack_nonce__: document.querySelector<HTMLMetaElement>('meta[name="csp-nonce"]')?.content })
createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>)
