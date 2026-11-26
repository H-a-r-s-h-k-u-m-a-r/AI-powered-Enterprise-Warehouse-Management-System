import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router-dom'
import { Shell } from './Shell'
import './styles.css'

const root = document.getElementById('root')
if (!root) throw new Error('Missing application root')

createRoot(root).render(<BrowserRouter><Shell /></BrowserRouter>)
