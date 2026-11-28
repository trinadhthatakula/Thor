import type { APIRoute } from 'astro'
import reference from '../../public/llms.txt?raw'

// Preserve the original singular URL for clients that bookmarked it.
export const GET: APIRoute = () => new Response(reference, {
  headers: { 'Content-Type': 'text/plain; charset=utf-8' },
})
