import { mount } from 'svelte';
import './lib/thema.css';
import './lib/basis.css';
import App from './App.svelte';

const ziel = document.getElementById('app');
if (!ziel) throw new Error('#app fehlt in index.html');

export default mount(App, { target: ziel });
