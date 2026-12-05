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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import org.junit.jupiter.api.Test;

public class TestDapAddress {

	@Test
	public void addresses() throws Exception {
		assertEquals(new InetSocketAddress(InetAddress.getLoopbackAddress(), 5005), DapAddress.parse("5005"));
		assertEquals(5005, DapAddress.parse("0.0.0.0:5005").getPort());
		assertTrue(DapAddress.parse("0.0.0.0:5005").getAddress().isAnyLocalAddress());
		assertEquals(4711, DapAddress.parse("[::1]:4711").getPort());
		assertThrows(java.io.IOException.class, ()->DapAddress.parse("x:abc"));
	}
}
