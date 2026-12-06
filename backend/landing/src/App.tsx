import { useEffect, useRef, useState } from 'react'
import { ArrowRight, Check, CheckCheck, Copy, Link, MessageCircle, Monitor, Moon, Share2, ShieldCheck, Sun, Users } from 'lucide-react'
import { Toaster, toast } from 'sonner'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogTrigger } from '@/components/ui/dialog'
import { DropdownMenu, DropdownMenuContent, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuTrigger } from '@/components/ui/dropdown-menu'
import { CardBody, CardContainer, CardItem } from '@/components/ui/3d-card'
type Theme = 'light' | 'dark' | 'system'
function initialTheme(): Theme { try { const v = localStorage.getItem('mango-landing-theme'); return v === 'light' || v === 'dark' ? v : 'system' } catch { return 'system' } }
const features = [
  { icon: MessageCircle, title: 'Разговоры', text: 'Личные и групповые чаты, файлы и реакции. Продолжайте переписку с телефона или компьютера.', note: 'Ближе, даже на расстоянии' },
  { icon: CheckCheck, title: 'Совместные задачи', text: 'Назначайте исполнителей, меняйте статусы, обсуждайте детали и следите за сроками.', note: 'От идеи к следующему шагу' },
  { icon: ShieldCheck, title: 'Ваше пространство', text: 'Общий сервер для Android и веб-версии. Управление пользователями и настройками — в отдельной админ-панели.', note: 'Всё на своём месте' },
]
function Brand() { return <a className="brand" href="/" aria-label="Mango — главная"><img src="/web/mango-mark.svg" width="42" height="42" alt="" /><span>Mango<span className="brand-sub">MESSENGER</span></span></a> }
export function App() {
  const [theme, setTheme] = useState<Theme>(initialTheme)
  const [dark, setDark] = useState(false)
  const [copying, setCopying] = useState(false)
  const pending = useRef(false)
  const link = new URL('/web/', location.origin).href
  useEffect(() => {
    const media = matchMedia('(prefers-color-scheme: dark)')
    const apply = () => { const d = theme === 'dark' || theme === 'system' && media.matches; setDark(d); document.documentElement.classList.toggle('dark', d) }
    apply(); media.addEventListener('change', apply)
    try { localStorage.setItem('mango-landing-theme', theme) } catch { /* Theme works in this session. */ }
    return () => media.removeEventListener('change', apply)
  }, [theme])
  async function copyLink() {
    if (pending.current) return
    pending.current = true; setCopying(true)
    try { await navigator.clipboard.writeText(link); toast.success('Ссылка скопирована', { id: 'share-link', description: 'Теперь её можно отправить вашей команде.' }) }
    catch { toast.error('Не удалось скопировать ссылку', { id: 'share-link', description: 'Браузер запретил доступ к буферу. Выделите ссылку в поле и скопируйте вручную.' }) }
    finally { pending.current = false; setCopying(false) }
  }
  return <>
    <a className="skip-link" href="#main">К содержимому</a>
    <header className="site-header page-width"><Brand /><nav aria-label="Главная навигация"><a className="features-link" href="#features">Возможности</a>
      <DropdownMenu><DropdownMenuTrigger asChild><Button variant="ghost" size="icon" aria-label="Оформление">{dark ? <Moon /> : <Sun />}</Button></DropdownMenuTrigger><DropdownMenuContent align="end"><DropdownMenuRadioGroup value={theme} onValueChange={v => setTheme(v as Theme)}><DropdownMenuRadioItem value="light"><Sun />Светлая</DropdownMenuRadioItem><DropdownMenuRadioItem value="dark"><Moon />Тёмная</DropdownMenuRadioItem><DropdownMenuRadioItem value="system"><Monitor />Как на устройстве</DropdownMenuRadioItem></DropdownMenuRadioGroup></DropdownMenuContent></DropdownMenu>
      <Button asChild variant="outline"><a href="/web/">Войти <ArrowRight /></a></Button></nav></header>
    <main id="main" className="page-width"><section className="hero" aria-labelledby="hero-title">
      <div className="hero-copy"><p className="eyebrow"><span className="status-dot" />ОБЩЕНИЕ. КОМАНДА. РЕЗУЛЬТАТ.</p><h1 id="hero-title">Хорошие идеи<br />становятся <span>делами.</span></h1><p className="lead">Обсуждайте в чатах, ставьте задачи и двигайтесь вперёд вместе. Mango соединяет разговоры и работу в одном пространстве.</p><div className="hero-actions"><Button asChild size="lg"><a href="/web/">Открыть Mango <ArrowRight /></a></Button><Button asChild size="lg" variant="ghost"><a href="#features">Что внутри</a></Button></div><p className="footnote"><Monitor size={16} />Один аккаунт для Android и браузера.</p></div>
      <div className="hero-visual"><span className="visual-caption">ОДНО ПРОСТРАНСТВО. ОБЩИЙ РИТМ.</span><CardContainer><CardBody className="team-card" aria-label="Пример организации чата и задачи">
        <CardItem translateZ={20} className="team-header"><span className="team-avatar"><Users /></span><div><h2>Моя команда</h2><p>От разговора к результату</p></div><span className="example-label">Пример</span></CardItem>
        <CardItem translateZ={35} className="demo-message"><span className="demo-author">Идея</span><p>Есть идея для нового проекта <span aria-hidden="true">✨</span></p><span className="message-note">Обсудить в чате</span></CardItem>
        <CardItem translateZ={45} className="demo-message outgoing"><p>Давайте начнём.<br />Я подготовлю план.</p><span className="message-note">Договориться о следующем шаге <CheckCheck size={14} /></span></CardItem>
        <CardItem translateZ={55} className="demo-task"><div className="task-check"><Check size={19} /></div><div><span className="task-kicker">СОВМЕСТНАЯ ЗАДАЧА</span><h3>Подготовить план проекта</h3><div className="task-meta"><span className="task-status">В работе</span><span><Users size={13} />Команда</span></div></div></CardItem>
        <CardItem translateZ={15} className="team-footer"><span>Меньше потерянных идей.<br /><strong>Больше ясности.</strong></span><a href="/web/" aria-label="Открыть свою команду в Mango"><ArrowRight /></a></CardItem>
      </CardBody></CardContainer></div></section>
      <section className="features" id="features" aria-labelledby="features-title"><div className="section-heading"><div><p className="eyebrow">ПРОСТО БЫТЬ НА СВЯЗИ</p><h2 id="features-title">Всё рядом, когда нужно</h2></div><span className="section-note">Для разговоров, планов<br />и маленьких побед.</span></div><div className="features-grid">{features.map(({ icon: Icon, title, text, note }, i) => <article className="feature" key={title}><div className="feature-top"><Icon size={25} /><span>0{i + 1}</span></div><h3>{title}</h3><p>{text}</p><span className="feature-note">{note}</span></article>)}</div></section>
      <section className="start-panel"><div><p className="eyebrow">ВАША КОМАНДА УЖЕ БЛИЖЕ</p><h2>Начните с одного сообщения.</h2><p>Войдите в свой Mango — команда уже ближе.</p></div><div className="start-actions"><Button asChild size="lg"><a href="/web/">Перейти к входу <ArrowRight /></a></Button><Dialog><DialogTrigger asChild><Button variant="outline"><Share2 />Поделиться Mango</Button></DialogTrigger><DialogContent><DialogHeader><DialogTitle>Пригласите команду в Mango</DialogTitle><DialogDescription>Отправьте ссылку на веб-версию. Каждый участник входит в свой аккаунт.</DialogDescription></DialogHeader><label htmlFor="share-link" className="share-label"><Link size={16} />Ссылка на веб-версию</label><Input id="share-link" value={link} readOnly onFocus={e => e.target.select()} /><Button onClick={copyLink} disabled={copying}><Copy />{copying ? 'Копируем…' : 'Скопировать ссылку'}</Button></DialogContent></Dialog></div></section>
    </main><footer className="site-footer page-width"><Brand /><span>Общение и дела вместе.</span><a href="/admin/">Администрирование <ArrowRight size={14} /></a></footer><Toaster theme={dark ? 'dark' : 'light'} position="bottom-right" closeButton toastOptions={{ className: 'mango-toast' }} />
  </>
}
