/**
 *	Copyright 2026 Tony Bringardner
 *
 *	Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the License.
 *	You may obtain a copy of the License at
 *
 *	http://www.apache.org/licenses/LICENSE-2.0
 *
 *	Unless required by applicable law or agreed to in writing, software distributed under the License is distributed
 *	on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for
 *	the specific language governing permissions and limitations under the License.
 */
package us.bringardner.fshdb;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/**
 * The address on fshdb's command line for a DAP connection: {@code PORT} (this machine only) or
 * {@code HOST:PORT}, with an IPv6 host in brackets.
 */
public class DapAddress {

	private DapAddress() {
	}

	/**
	 * @param spec PORT or [HOST:]PORT
	 * @return the address; a port alone is the loopback address's
	 * @throws IOException if the port isn't one, or the host is unknown
	 */
	public static InetSocketAddress parse(String spec) throws IOException {
		String host = null;
		String port = spec.trim();
		int colon = port.lastIndexOf(':');
		if( colon >= 0 ) {
			host = port.substring(0, colon);
			port = port.substring(colon+1);
		}
		int p;
		try {
			p = Integer.parseInt(port);
		} catch (NumberFormatException e) {
			throw new IOException("Not a port: "+spec);
		}
		if( p < 0 || p > 65535 ) {
			throw new IOException("Not a port: "+spec);
		}
		if( host == null || host.isEmpty()) {
			return new InetSocketAddress(InetAddress.getLoopbackAddress(), p);
		}
		if( host.startsWith("[") && host.endsWith("]")) {
			host = host.substring(1, host.length()-1);
		}
		return new InetSocketAddress(InetAddress.getByName(host), p);
	}
}
