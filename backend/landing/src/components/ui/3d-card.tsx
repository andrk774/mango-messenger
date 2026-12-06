// Aceternity UI / Manu Arora: https://ui.aceternity.com/registry/3d-card.json
// Local adaptation: typed items, bounded tilt, touch and reduced-motion support.
import { createContext, useContext, useEffect, useRef, useState, type HTMLAttributes, type ReactNode } from 'react'
import { cn } from '@/lib/utils'
const HoverContext = createContext(false)
export function CardContainer({ children, className, containerClassName }: { children: ReactNode; className?: string; containerClassName?: string }) {
  const ref = useRef<HTMLDivElement>(null)
  const [active, setActive] = useState(false)
  const [allowed, setAllowed] = useState(false)
  useEffect(() => {
    const media = matchMedia('(prefers-reduced-motion: no-preference) and (hover: hover) and (pointer: fine)')
    const update = () => { setAllowed(media.matches); setActive(false); if (ref.current) ref.current.style.transform = 'none' }
    update(); media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [])
  const reset = () => { setActive(false); if (ref.current) ref.current.style.transform = 'none' }
  return <HoverContext.Provider value={allowed && active}><div className={cn('card-perspective', containerClassName)}>
    <div ref={ref} data-testid="tilt-card" className={cn('card-tilt', className)} onPointerLeave={reset} onFocusCapture={reset} onPointerMove={e => {
      if (!allowed || e.pointerType !== 'mouse' || !ref.current || ref.current.contains(document.activeElement)) return
      const b = ref.current.getBoundingClientRect()
      const x = Math.max(-5, Math.min(5, ((e.clientX - b.left) / b.width - .5) * 10))
      const y = Math.max(-5, Math.min(5, ((e.clientY - b.top) / b.height - .5) * -10))
      ref.current.style.transform = `rotateY(${x}deg) rotateX(${y}deg)`; setActive(true)
    }}>{children}</div>
  </div></HoverContext.Provider>
}
export function CardBody({ className, ...props }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('card-body', className)} {...props} /> }
export function CardItem({ translateZ = 0, className, style, ...props }: HTMLAttributes<HTMLDivElement> & { translateZ?: number }) {
  const active = useContext(HoverContext)
  return <div className={cn('card-item', className)} style={{ ...style, transform: active ? `translateZ(${translateZ}px)` : 'none' }} {...props} />
}
